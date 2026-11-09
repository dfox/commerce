# Checkout

[← README](../README.md)

`CheckoutService` coordinates the cart, inventory, product and order repositories and the payment processor, acting as a small process manager. Cart and inventory are separate aggregates with no shared transaction, so the flow relies on ordering, version checks and compensation.

## Adding to a cart holds nothing

Stock is checked when adding to a cart, but only as advice: two carts can both add the last unit, and checkout makes the final decision. A cart item isn't a claim on stock, so abandoned carts can't lock up inventory. The cost is that a shopper can learn at checkout that an item has sold out.

The check only applies to increases. A decrease is always allowed, even if the cart holds more than is now available, so a shopper can always fix an oversubscribed cart. Adding an item looks the product up first, to record its version on the cart, so an unknown product is reported before the cart's own checks, such as an invalid quantity.

## Starting

`POST /cart/{id}/checkout` calls `CheckoutService.start`:

1. Find the cart, or return 404.
2. If the cart already has an active checkout, return it. Repeating a start is safe, including while another request is completing.
3. If a checkout that has ended, such as one that expired, still holds the cart, end it.
4. Reject an empty cart, and find every product in it, or return `ProductsNotFound` with every one that's gone.
5. Build a `Reservation` that records the **cart version** it was made from and each product's **current price**, then reserve. `reserve` holds stock for every line or for none. If lines are short, `InsufficientStock` lists **every** short line, so the shopper can fix them all at once.
6. Hold the cart with `CartCheckoutStarted` at its next version. If the cart changed since step 1, the save fails, the reservation is released as `CART_CHANGED`, and the start returns 409, before any money is involved.

A cart can have only one open reservation. If another request reserved after step 2, `ActiveReservationExists` carries the winner and is returned as a success, so concurrent starts converge on one checkout.

The shop then shows the checkout's total, a countdown to its `expiresAt` 10 minutes away, and the fake processor's test cards.

## The checkout holds the cart

`CartCheckoutStarted` puts the cart in a checking-out state, and the `Cart` itself refuses item changes in that state with `CheckoutInProgress`. Because the hold is saved at the cart's next version, the version check makes it atomic: a change that slips in between reading the cart and holding it makes the hold fail, before any payment, and the stock goes back.

Completion therefore can't meet a changed cart. Nothing after the payment can fail for a business reason, so no payment ever needs undoing, and the shopper is never sold something different from what the reservation holds.

Cancelling ends the hold with `CartCheckoutEnded`. An expired checkout needs no timer: `releaseEndedCheckout` ends its hold the next time the cart is changed or checked out. It releases the reservation first, because until then expiry is only a reading of the clock, and a completion that read its clock just before expiry could still begin. If that completion got in first, the cart stays held and the change is refused.

## Prices are fixed when a checkout starts

Starting a checkout copies each product's current price onto the reservation's lines as `unitPrice`. From then on the shopper pays those prices, even if an admin changes one, and the API reads a checkout's prices from its lines rather than from the product. `Reservation.total` is what payment charges, and completing copies the prices onto the order.

The prices are on the reservation rather than in a separate store because that makes it one write. A separate store would need a second write with no shared transaction, so a checkout could exist without prices. Keeping them together also means concurrent starts and repeated completes need no extra code to agree on prices. The cost is that an inventory type holds a field that inventory doesn't use.

## Completing

`POST /checkout/{id}/complete`, with the chosen card's token, calls `CheckoutService.complete`:

```
findReservation
  └─ NonCancellable:
       beginCompletion            Active → Completing (expiry can no longer take it)
       find every product         the order records them, so all must exist
         └─ missing   → abandonCompletion   Completing → Active, 409 naming every one
       authorize, then capture    take reservation.total from the card
         └─ fails     → abandonCompletion   Completing → Active, 402, 400 or 503
       save CartCheckedOut        the checkout holds the cart, so this can't conflict
       save OrderPlaced           the record of the sale
       commit                     Completing → Committed, stock sold
```

The order is deliberate, "so that a failure can't lose a sale, strand stock or take money for nothing."

- **Everything that can fail happens before the payment.** The products are found first, because the order copies each one's SKU and every translation. If any are gone, completing returns `ProductsNotFound` and the checkout stays active with nothing charged.
- **An order is placed once the money is taken.** Its ID is the checkout's, and only one request gets past `beginCompletion`, so retrying can't place a second one.
- **`NonCancellable` makes completion finish.** If the caller disconnects partway, stopping "would leave the reservation completing forever, holding its stock and blocking its cart."
- **Failures after the payment are bugs.** A failing cart save, order save or commit throws an `IllegalStateException` naming the guarantee it relied on, such as that only the checkout can change a cart it holds.
- **A declined card makes the reservation active again**, still holding its stock and prices, so the shopper can try another card. If it's past its expiry by then, it expires as usual.

Afterwards, `RevenueService` adds the `OrderPlaced` to its running total, which the admin page receives live.

## Payment

`PaymentProcessor` is a domain interface modelled on card processors' APIs, such as Stripe's manual capture, Adyen's authorise and capture, and Braintree's authorize and settle. Authorizing holds money on the card, capturing takes it and voiding releases the hold. Checkout captures straight after authorizing, because the checkout holds its cart, so no payment needs undoing. `void` is part of the interface because every vendor has one, but checkout doesn't use it.

- **Every call takes an idempotency key**, and repeating a call with the same key returns its first result, so a timed-out call can be retried. Capture and void are keyed by the authorization, so neither can happen twice. Each attempt to complete gets its own authorization key, so after a decline the same checkout can try another card.
- **The card is a token**, as a vendor's client library would make in the browser, so card details never reach the server. `FakePaymentProcessor` decides each payment from tokens named after Stripe's test payment methods, such as `pm_card_visa`, which succeeds, and `pm_card_chargeDeclinedInsufficientFunds`. `pm_card_refundFail` pays but refuses any refund, for [returns](returns.md).
- **A decline is the shopper's to fix**, so it's a 402 with the reason. An unknown token is a 400, and an unavailable processor is a 503. Each leaves the checkout active.
- **The processor publishes what it did**, as a vendor's webhooks do: `PaymentAuthorized`, `PaymentCaptured` and `PaymentVoided` on its `events` flow, and `PaymentFailed` on its `errors` flow. Checkout passes its ID as the authorization's `reference`, so every event names its checkout. A repeated call publishes nothing, because nothing happened again.

## Idempotency

The caller of a completion can lose the response without knowing whether it succeeded *(inferred)*, so every checkout action is safe to repeat:

| Repeated call | Result |
|---|---|
| `start` with an active checkout | Returns the same checkout |
| `complete` after success | Returns the same result, with no changes and no more money taken |
| `complete` after a decline | Tries again with the card it's given |
| `cancel` after cancel or expiry | Returns its status, with no changes |
| `complete` or `cancel` while completing | 409 `CHECKOUT_IN_PROGRESS` |
| `complete` after a release, or `cancel` after commit | 409 saying how it closed, such as `CHECKOUT_CANCELLED` or `CHECKOUT_COMPLETED` |

## Reservation states

```
             beginCompletion                commit
  Active ───────────────────▶ Completing ───────────▶ Committed
    │  ◀───────────────────
    │    abandonCompletion,
    │    payment failed
    │ cancel, expiry, or the cart changed before the checkout held it
    ▼
  Released(CANCELLED | EXPIRED | CART_CHANGED)
```

- **`Completing` exists** so a reservation can't expire or be cancelled while payment and the cart update are happening. Nothing can release it, because its payment may already have been taken. It has no event, because it doesn't change stock: stock history is on the ledger, while reservation status is a plain field.
- **Releasing is idempotent and keeps the first reason.** A checkout that expired and is then cancelled still reports `EXPIRED`.
- **Calls that make no sense for a state** return `ReservationInProgress` or `ReservationClosed`, while calls that only a bug could make, such as committing an `Active` reservation, throw.

## Expiry is logical first and physical later

A reservation expires at `expiresAt`, 10 minutes after it starts. No timer has to fire for that to take effect, because everything that reads a reservation checks the time:

| Where | Effect |
|---|---|
| `findAvailability`, `findStock` | Count a due reservation's stock as available, **without changing anything** |
| `findActiveReservation` | Treats an expired reservation as absent, so the cart can change immediately |
| Changing or checking out the cart | Releases its expired checkout's reservation before letting go of the cart, so a completion that read the clock just before expiry fails rather than taking money |
| `reserve`, `remove` | Release due reservations first, so their stock and carts are free |
| `beginCompletion` | Refuses and releases an expired reservation |
| Background sweep | `CheckoutService.expireReservations` releases due reservations within 5 seconds, writing the ledger events |

Correctness never depends on the sweep: its job is to make the ledger catch up. Queries stay pure reads, so a query never writes. `Completing` reservations never count as expired, because `isExpiredAt` is only true for `Active`.

In the shop, when the countdown reaches zero, the page reloads to ask the server, because the two clocks can differ.
