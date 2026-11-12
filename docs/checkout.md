# Checkout

[← README](../README.md)

`CheckoutService` coordinates the cart, the checkout, inventory, the product and order repositories, and the payment processor, acting as a small process manager. They share no transaction, so the flow relies on ordering, version checks and compensation.

The `Checkout` aggregate, in sales, decides what can happen: whether a checkout can still be paid for, cancelled or expired. The others follow it. The cart is held so its items can't change, and inventory holds the stock under a `Reservation` that knows nothing about carts, prices or why it ends. See [Bounded contexts](contexts.md) for why the two are separate.

## Adding to a cart holds nothing

Stock is checked when adding to a cart, but only as advice: two carts can both add the last unit, and checkout makes the final decision. A cart item isn't a claim on stock, so abandoned carts can't lock up inventory. The cost is that a shopper can learn at checkout that an item has sold out.

The check only applies to increases. A decrease is always allowed, even if the cart holds more than is now available, so a shopper can always fix an oversubscribed cart. Adding an item looks the product up first, to record its version on the cart, so an unknown product is reported before the cart's own checks, such as an invalid quantity.

## Starting

`POST /cart/{id}/checkout` calls `CheckoutService.start`:

1. Find the cart, or return 404.
2. If the cart already has an open checkout that isn't due to expire, return it. Repeating a start is safe, including while another request is completing.
3. If a checkout that has ended, such as one that expired, still holds the cart, end it.
4. Reject an empty cart, and find every product in it, or return `ProductsNotFound` with every one that's gone.
5. Reserve the stock, with the cart as the reservation's **holder**. `reserve` holds stock for every line or for none. If lines are short, `InsufficientStock` lists **every** short line, so the shopper can fix them all at once.
6. Record `CheckoutStarted`, with the **cart version** it was made from, each product's **current price**, the reservation and the expiry.
7. Hold the cart with `CartCheckoutStarted` at its next version. If the cart changed since step 1, the save fails, the checkout ends as `CART_CHANGED`, its stock goes back, and the start returns 409, before any money is involved.

A holder can have only one active reservation, so two starts for the same cart can't both hold stock. A pinned one is being bought, so it doesn't count, and a cart can start its next checkout before inventory has sold the last one's stock. If another request reserved after step 2, its checkout is returned as a success once it's recorded, so concurrent starts converge on one checkout. In the moment before it's recorded, the start returns 409 `CHECKOUT_IN_PROGRESS`, and trying again gets it. A reservation with no checkout that was asked for more than a minute ago can't belong to a request that's still starting, so it was left by one that stopped: the start releases it and reserves again.

The shop then shows the checkout's total, a countdown to its `expiresAt` 10 minutes away, and the fake processor's test cards.

## The checkout holds the cart

`CartCheckoutStarted` puts the cart in a checking-out state, and the `Cart` itself refuses item changes in that state with `CheckoutInProgress`. Because the hold is saved at the cart's next version, the version check makes it atomic: a change that slips in between reading the cart and holding it makes the hold fail, before any payment, and the stock goes back.

Completion therefore can't meet a changed cart. Nothing after the payment can fail for a business reason, so no payment ever needs undoing, and the shopper is never sold something different from what the checkout holds.

Cancelling ends the hold with `CartCheckoutEnded`. An expired checkout needs no timer: `releaseEndedCheckout` ends its hold the next time the cart is changed or checked out. It records the checkout's expiry first, because until then expiry is only a reading of the clock, and a completion that read its clock just before expiry could still begin. If that completion got in first, the checkout's version has moved on, so recording the expiry fails, the cart stays held and the change is refused.

## Prices are fixed when a checkout starts

Starting a checkout copies each product's current price onto the checkout's lines as `unitPrice`. From then on the shopper pays those prices, even if an admin changes one, and the API reads a checkout's prices from its lines rather than from the product. `Checkout.total` is what payment charges, and completing copies the prices onto the order.

The prices belong to sales, so they're on the `Checkout` rather than on inventory's reservation. That costs a second write when starting, with no shared transaction: if the server stopped between reserving and recording the checkout, the stock would stay held with no checkout. The cart's next start finds it, by the reservation's `requestedAt`, and replaces it, as above. Until the cart starts again, or the reservation expires, other shoppers can't have that stock.

Holding the cart is a third write. If the server stopped after recording the checkout but before holding the cart, the checkout would be active while the cart could still change, and paying would buy the checkout's lines and leave the cart's items behind. So the next start, and any attempt to pay, first checks that the cart holds the checkout. If not, and the reservation was asked for more than a minute ago, the request that started it has stopped: the checkout holds the cart now if the cart is still at the version it recorded, and otherwise ends as `CART_CHANGED` and gives its stock back, and a start then begins a new one. A younger one may still be held by its own request, so the caller gets 409 `CHECKOUT_IN_PROGRESS` and tries again.

## Completing

`POST /checkout/{id}/complete`, with the chosen card's token, calls `CheckoutService.complete`:

```
findById
  └─ NonCancellable:
       record CheckoutCompletionBegan   Active → Completing, which only one request can do
       pin                              the reservation can no longer expire
         └─ released by the sweep → abandon, 409 CHECKOUT_EXPIRED
       find every product               the order records them, so all must exist
         └─ missing   → unpin, abandon  Completing → Active, 409 naming every one
       authorize, then capture          take checkout.total from the card
         └─ fails     → settle          ask the processor what happened:
                                          taken     → finish the sale as below
                                          not taken → void holds, unpin, abandon:
                                                     Completing → Active, 402, 400 or 503
                                          can't say → stay Completing for recovery, 503
       save CartCheckedOut              the checkout holds the cart, so this can't conflict
       save OrderPlaced                 the record of the sale, which publishes SaleRecorded
       record CheckoutCompleted         Completing → Completed, which publishes CheckoutPaid
```

**The capture's webhook finishes the sale too.** When the processor takes the money, it sends `PaymentCaptured`, naming the checkout as its reference, to the `payment-webhooks` topic, and the `sales-from-payment-webhooks` subscription hands it to `CheckoutService.handle`. That finishes the sale exactly as the request does, so whichever gets there first does each step, and the other finds it done: a cart the checkout no longer holds was checked out already, an order with the checkout's ID was placed already, and a checkout that conflicts when it's completed was completed already. Usually the request wins, and the webhook finds the checkout completed. But if the server stops after the money is taken, the webhook is already saved, so the subscription finishes the sale as soon as it reads it, rather than leaving it for recovery 5 minutes later. This is how real integrations with a card processor work: the webhook, not the browser's request, is what says the money was taken. A capture for a checkout that isn't completing, which only a bug could make, is refused with `PaidCheckoutNotCompleting`, so it's retried and becomes a [dead letter](processes.md#dead-letters) for a person to refund.

Selling the stock isn't part of it. Inventory hears of `CheckoutPaid` and commits the pinned reservation, which is [choreography](processes.md) rather than a call, so the stock shows as held rather than sold for a moment after the sale. `CheckoutPaid` is translated from `CheckoutCompleted` once the checkout is saved, by the `sales-from-checkouts` subscription, so inventory can't miss it, even if the server stops: the saved event is translated when the server starts again.

The order is deliberate, "so that a failure can't lose a sale, strand stock or take money for nothing."

- **The checkout is the gate.** Recording `CheckoutCompletionBegan` changes its version, so of two requests completing at once, or a completion racing a cancel or the sweep, only one can save. The other decides again from the latest checkout and reports why it can't go ahead, such as `CHECKOUT_IN_PROGRESS`. Only the request that began paying holds `Checkout.completing`, whose `complete` and `abandon` can't fail.
- **Everything that can fail happens before the payment.** The products are found first, because the order copies each one's SKU and every translation. If any are gone, completing returns `ProductsNotFound` and the checkout stays active with nothing charged.
- **An order is placed once the money is taken.** Its ID is the checkout's, and only one request can begin paying, so retrying can't place a second one.
- **`NonCancellable` makes completion finish.** If the caller disconnects partway, stopping "would leave the checkout completing forever, holding its stock and blocking its cart."
- **Failures after the payment are bugs.** A failing cart save, order save or checkout save throws an `IllegalStateException` naming the guarantee it relied on, such as that only the checkout can change a cart it holds. A conflict with the capture's webhook finishing the same sale isn't a failure, since it means the step is done.
- **A declined card makes the checkout active again**, still holding its stock and prices, so the shopper can try another card. If it's past its expiry by then, it expires as usual.

Afterwards, the `product-sales` subscription hears of `SaleRecorded` and adds it to the sales and the revenue total, which the admin page receives live.

## Payment

`PaymentProcessor` is a domain interface modelled on card processors' APIs, such as Stripe's manual capture, Adyen's authorise and capture, and Braintree's authorize and settle. Authorizing holds money on the card, capturing takes it and voiding releases the hold. Checkout captures straight after authorizing, because the checkout holds its cart, so a payment that goes through never needs undoing. Checkout voids an authorization only when a payment fails part way, so no hold is left on the card.

- **Every call takes an idempotency key**, and repeating a call with the same key returns its first result, so a timed-out call can be retried. Capture and void are keyed by the authorization, so neither can happen twice. Each attempt to complete gets its own authorization key, so after a decline the same checkout can try another card.
- **The card is a token**, as a vendor's client library would make in the browser, so card details never reach the server. `FakePaymentProcessor` decides each payment from tokens named after Stripe's test payment methods, such as `pm_card_visa`, which succeeds, and `pm_card_chargeDeclinedInsufficientFunds`. `pm_card_refundFail` pays but refuses any refund, for [returns](returns.md).
- **A decline is the shopper's to fix**, so it's a 402 with the reason. An unknown token is a 400, and an unavailable processor is a 503. Each leaves the checkout active, unless the processor can't say what happened, as below.
- **A failed payment is settled, not just abandoned.** A payment can get further than its answer says: an authorization whose answer was lost still holds money, and a capture whose answer was lost has taken it. So when paying fails, checkout asks the processor what really happened, as recovery does. If the money was taken, it finishes the sale and returns the completed checkout. If not, it voids every authorization still held for the checkout, found by its reference with `findAuthorizations`, and the checkout is active again. If the processor can't answer, or can't void a hold, the request fails with a 503 and the checkout stays `Completing`, holding its stock and cart, until recovery settles it, so no money on the card is forgotten.
- **A checkout left completing is recovered.** If the request paying for a checkout stops part way, such as when the server stops, the checkout would stay `Completing`, holding its cart, with its stock pinned for good. If the money was taken, the capture's webhook finishes the sale at once, as above. If not, nothing else says the request stopped, so `CheckoutService.recoverCompletions`, which runs every 5 seconds, finds checkouts that began paying more than 5 minutes ago, long after any request would have finished, and asks the processor whether their money was taken, by the checkout's reference. If it was, which only happens once every hold is pinned, it finishes pinning any product that stopped part way, checks out the cart and places the order unless that's done already, and completes the checkout, so inventory sells the stock as usual. If not, it voids any authorization still holding money, unpins the stock, finishing an unpin that stopped part way, and abandons the completion, so the checkout is active again, to be paid for or to expire. If the processor can't say, or can't void a hold, it tries again on the next run.
- **The processor sends what it did as webhooks**, as a vendor does: `PaymentAuthorized`, `PaymentCaptured`, `PaymentVoided` and `PaymentRefunded`, and `PaymentFailed` for each call it refused. Each call it answers sends exactly one, to the `payment-webhooks` topic, naming the call's idempotency key, as Stripe's events name the request that caused them, and `PaymentAuthorized` names the card. That makes the webhooks a complete record, so the processor's authorizations, captures, refunds and answers are built from them, and survive a restart as a vendor's would. Checkout passes its ID as the authorization's `reference`, so every event names its checkout. A repeated call sends nothing, because nothing happened again, and gets the answer the first call's webhook recorded.

## Idempotency

The caller of a completion can lose the response without knowing whether it succeeded *(inferred)*, so every checkout action is safe to repeat:

| Repeated call | Result |
|---|---|
| `start` with an open checkout | Returns the same checkout |
| `complete` after success | Returns the same result, with no changes and no more money taken |
| `complete` after a decline | Tries again with the card it's given |
| `cancel` after cancel or expiry | Returns its status, with no changes |
| `complete` or `cancel` while completing | 409 `CHECKOUT_IN_PROGRESS` |
| `complete` after it ended, or `cancel` after it completed | 409 saying how it closed, such as `CHECKOUT_CANCELLED` or `CHECKOUT_COMPLETED` |

## Checkout states

```
             CheckoutCompletionBegan           CheckoutCompleted
  Active ─────────────────────────▶ Completing ─────────────────▶ Completed
    │  ◀─────────────────────────
    │    CheckoutCompletionAbandoned,
    │    payment failed
    │ cancel, expiry, or the cart changed before the checkout held it
    ▼
  Ended(CANCELLED | EXPIRED | CART_CHANGED)
```

- **`Completing` exists** so a checkout can't expire or be cancelled while payment and the cart update are happening. While it's completing, its reservation is **pinned**, so inventory won't let it lapse or release it either, because its payment may already have been taken.
- **Cancelling one that was already due records `EXPIRED`**, because that's what happened first, and cancelling an ended one returns it as it is.
- **Calls that make no sense for a state** return `CheckoutCompleting` or `CheckoutClosed`, while calls that only a bug could make, such as completing a checkout that isn't being paid for, throw.

Inventory's `Reservation` has states of its own, in its own language: `Active`, `Pinned`, `Committed`, and `Released` because it was `REQUESTED` or `EXPIRED`. It doesn't know why a checkout ended, so the event log shows that on `CheckoutEnded`.

## Expiry is logical first and physical later

A checkout and its reservation both expire at `expiresAt`, 10 minutes after the checkout starts. No timer has to fire for that to take effect, because everything that reads either checks the time:

| Where | Effect |
|---|---|
| `Checkout.statusAt` | A checkout that's due counts as `Ended(EXPIRED)`, before anything records it |
| `findAvailability`, `findStock` | Count a due reservation's stock as available, **without changing anything** |
| Finding a cart's checkout | Leaves out one that's due, so the cart can change immediately |
| Changing or checking out the cart | Records its checkout's expiry before letting go of the cart, so a completion that read the clock just before expiry fails rather than taking money |
| `reserve`, `remove` | A hold that has run out doesn't count, so its stock and its holder are free at once, before anything releases it |
| `complete` | Records the expiry of a due checkout and releases its stock |
| `cancel` | Records `EXPIRED` rather than `CANCELLED` for a due checkout |
| Background sweep | `CheckoutService.expireReservations` releases due reservations, a batch at a time, and records due checkouts as expired within 5 seconds |

The sweep reads due checkouts a batch of `Page.SIZE` at a time, soonest to expire first, so a backlog never has to be held at once. Each batch starts after the last checkout of the one before, by when it expires and its ID, so a checkout that another request changed first, such as one being paid for, is passed over rather than read again, and the sweep always finishes. The in-memory repository keeps active checkouts indexed by when they expire, so it reads only those that are due.

Correctness never depends on the sweep: its job is to make the records catch up. Queries stay pure reads, so a query never writes. A completing checkout never counts as expired, because `isExpiredAt` is only true for `Active`, and its reservation is pinned for the same reason.

In the shop, when the countdown reaches zero, the page reloads to ask the server, because the two clocks can differ. If the server still has it active, the page asks again every 5 seconds until the server agrees.
