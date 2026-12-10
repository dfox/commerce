# Checkout

[← README](../../README.md)

Checkout is where most of the hard problems in an online store end up. Money moves, stock runs out, shoppers double-click, and servers stop at the worst possible moment. `CheckoutService` coordinates the cart, the checkout, inventory, the product and order repositories, and the payment processor, acting as a small process manager. They share no transaction, so the flow relies on ordering, version checks and compensation.

The `Checkout` aggregate, in sales, decides what can happen: whether a checkout can still be paid for, cancelled or expired. The others follow it. The cart is held so its items can't change, and inventory holds the stock under a `Reservation` that knows nothing about carts, prices or why it ends. [Bounded contexts](contexts.md) explains why the two are kept apart.

## Adding to a cart holds nothing

Stock is checked when something is added to a cart, but only as advice. Two carts can both add the last unit, and checkout makes the final decision. A cart item isn't a claim on stock, so abandoned carts can't lock up inventory. The cost is that a shopper can find out at checkout that an item has sold out.

The check only applies when a quantity goes up. Lowering one is always allowed, even if the cart holds more than is now available, so a shopper can always fix a cart that asks for too much. Adding an item looks the product up first, to record its version on the cart, so an unknown product is reported before the cart's own checks, such as an invalid quantity.

## Starting

`POST /cart/checkout` calls `CheckoutService.start`:

1. Find the shopper's cart, or return 404 if they have none.
2. If the cart already has an open checkout that isn't due to expire, return it. Repeating a start is safe, even while another request is completing.
3. If a checkout that has ended, such as one that expired, still holds the cart, end it.
4. Reject an empty cart, and find every product in it, or return `ProductsNotFound` with every one that's gone.
5. Reserve the stock, with the cart as the reservation's holder. `reserve` holds stock for every line or for none. If lines are short, `InsufficientStock` lists every short line, so the shopper can fix them all at once.
6. Record `CheckoutStarted`, with the cart version it was made from, each product's current price, the reservation and the expiry.
7. Hold the cart with `CartCheckoutStarted` at its next version. If the cart changed since step 1, the save fails. The checkout ends as `CART_CHANGED`, its stock goes back, and the start returns 409, all before any money is involved.

What if the shopper clicks "Checkout" twice? A holder can only have one active reservation, so two starts for the same cart can't both hold stock. A pinned reservation is being bought, so it doesn't count, and that means a cart can start its next checkout before inventory has sold the last one's stock.

If another request reserved after step 2, its checkout is returned as a success once it's recorded, so starts that happen at the same time end up with one checkout. In the moment before it's recorded, the start returns 409 `CHECKOUT_IN_PROGRESS`, and trying again gets it. A reservation with no checkout that was asked for more than a minute ago can't belong to a request that's still starting. It must have been left by one that stopped, so the start releases it and reserves again.

The shop then shows the checkout's total, a countdown to its `expiresAt` 10 minutes away, and the fake processor's test cards.

## The checkout holds the cart

Imagine a shopper with two browser tabs open. In one they click "Pay". In the other, at the same moment, they add another item to the cart. What did they just buy?

`CartCheckoutStarted` puts the cart in a checking-out state, and the `Cart` itself refuses item changes in that state with `CheckoutInProgress`. The hold is saved at the cart's next version, so the version check makes it atomic. If a change slips in between reading the cart and holding it, the hold fails, before any payment, and the stock goes back.

Therefore completing a checkout can never meet a changed cart. Nothing after the payment can fail for a business reason, so no payment ever needs undoing, and the shopper is never sold something different from what the checkout holds.

Cancelling ends the hold with `CartCheckoutEnded`. An expired checkout doesn't need a timer. `releaseEndedCheckout` ends its hold the next time the cart is changed or checked out. It records the checkout's expiry first, because until then expiry is only a reading of the clock, and a completion that read its clock just before expiry could still begin. If that completion got in first, the checkout's version has moved on, so recording the expiry fails, the cart stays held and the change is refused.

## Prices are fixed when a checkout starts

Starting a checkout copies each product's current price onto the checkout's lines as `unitPrice`. From then on the shopper pays those prices, even if an admin changes one, and the API reads a checkout's prices from its lines, not from the product. `Checkout.total` is what payment charges, and completing copies the prices onto the order.

The prices belong to sales, so they're on the `Checkout` and not on inventory's reservation. That costs a second write when starting, with no shared transaction. If the server stopped between reserving and recording the checkout, the stock would stay held with no checkout. The cart's next start finds it, by the reservation's `requestedAt`, and replaces it, as described above. Until the cart starts again, or the reservation expires, other shoppers can't have that stock.

Holding the cart is a third write. If the server stopped after recording the checkout but before holding the cart, the checkout would be active while the cart could still change. Paying would then buy the checkout's lines and leave the cart's items behind. So the next start, and any attempt to pay, first checks that the cart holds the checkout.

If it doesn't, and the reservation was asked for more than a minute ago, the request that started it has stopped. If the cart is still at the version the checkout recorded, the checkout holds it now. Otherwise the checkout ends as `CART_CHANGED` and gives its stock back, and a start then begins a new one. A younger reservation may still belong to a request that's running, so the caller gets 409 `CHECKOUT_IN_PROGRESS` and tries again.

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

The capture's webhook can finish the sale too. When the processor takes the money, it sends `PaymentCaptured`, naming the checkout as its reference, to the `payment-webhooks` topic. The `sales-from-payment-webhooks` subscription hands it to `CheckoutService.handle`, which finishes the sale exactly as the request does. Whichever gets there first does each step, and the other finds it done. A cart the checkout no longer holds was already checked out, and so was one that's gone, since a checked-out cart nobody holds can be merged away once its shopper signs in. An order with the checkout's ID was already placed, and a checkout that conflicts when it's completed was already completed.

The webhook also makes sure every product's hold is pinned first, in case the request stopped part way through pinning them. Say the webhook reads the checkout while it's still completing, and the request completes it a moment later. Inventory may then be selling the stock while the webhook pins it, so a product can have sold its hold before the reservation records the sale. A pinned reservation can't be released, so a hold that's gone can only have been sold, and the webhook counts that product as done.

Usually the request wins, and the webhook finds the checkout completed. But if the server stops after the money is taken, the webhook is already saved, so the subscription finishes the sale as soon as it reads it. It doesn't have to wait 5 minutes for recovery. This is how real integrations with a card processor work: it's the webhook, not the browser's request, that says the money was taken. A capture for a checkout that isn't completing could only come from a bug. It's refused with `PaidCheckoutNotCompleting`, so it's retried and becomes a [dead letter](processes.md#dead-letters) for a person to refund.

Selling the stock isn't part of completing. Inventory hears of `CheckoutPaid` and commits the pinned reservation. That's [choreography](processes.md) and not a call, so for a moment after the sale the stock shows as held, not yet sold. `CheckoutPaid` is published in the same transaction that saves `CheckoutCompleted`, as [Telling other contexts](processes.md#telling-other-contexts) explains. So inventory can't miss it, even if the server stops, since the checkout isn't completed unless it's published.

The order of these steps is deliberate. It's arranged so that a failure can't lose a sale, strand stock, or take money for nothing. Here's how each part does that.

The checkout is the gate. Recording `CheckoutCompletionBegan` changes its version, so of two requests completing at once, or a completion racing a cancel or the sweep, only one can save. The other handles its command again on the latest checkout and reports why it can't go ahead, such as `CHECKOUT_IN_PROGRESS`. Only the request that began paying holds `Checkout.completing`, whose `complete` and `abandon` can't fail.

Everything that can fail happens before the payment. The products are found first, because the order copies each one's SKU and every translation. If any are gone, completing returns `ProductsNotFound` and the checkout stays active with nothing charged.

An order is placed once the money is taken. Its ID is the checkout's, and only one request can begin paying, so a retry can't place a second order.

`NonCancellable` makes completion finish. If the shopper closes the tab halfway through, stopping would leave the checkout completing forever, holding its stock and blocking its cart.

Failures after the payment are bugs. A failing cart save, order save or checkout save throws an `IllegalStateException` naming the guarantee it relied on, such as that only the checkout can change a cart it holds. A conflict with the capture's webhook finishing the same sale isn't a failure, since it means the step is already done.

A declined card makes the checkout active again, still holding its stock and prices, so the shopper can try another card. If it's past its expiry by then, it expires as usual.

Afterwards, the sales report hears of `SaleRecorded` and adds it to the sales and the revenue total, which the admin page receives live.

## Payment

`PaymentProcessor` is a domain interface modelled on card processors' APIs, such as Stripe's manual capture, Adyen's authorise and capture, and Braintree's authorize and settle. Authorizing holds money on the card, capturing takes it, and voiding releases the hold. Checkout captures straight after authorizing, because the checkout holds its cart, so a payment that goes through never needs undoing. Checkout only voids an authorization when a payment fails partway, so no hold is left on the card.

Every call takes an idempotency key, and repeating a call with the same key returns its first result, so a call that timed out can be retried. Capture and void are keyed by the authorization, so neither can happen twice. Each attempt to complete gets its own authorization key, so after a decline the same checkout can try another card.

The card is a token, as a vendor's client library would make in the browser, so card details never reach the server. The fake payment processor's rules, `FakeProcessorRules`, decide each payment from tokens named after Stripe's test payment methods, such as `pm_card_visa`, which succeeds, and `pm_card_chargeDeclinedInsufficientFunds`. `pm_card_refundFail` pays but refuses any refund, which is useful for trying out [returns](returns.md).

A decline is the shopper's to fix, so it's a 402 with the reason. An unknown token is a 400, and an unavailable processor is a 503. Each one leaves the checkout active, unless the processor can't say what happened, as below.

When a payment fails, checkout settles it before giving up. A payment can get further than its answer says. An authorization whose answer was lost still holds money, and a capture whose answer was lost has taken it. So when paying fails, checkout asks the processor what really happened, as recovery does. If the money was taken, it finishes the sale and returns the completed checkout. If not, it voids every authorization still held for the checkout, found by its reference with `findAuthorizations`, and the checkout is active again. If the processor can't answer, or can't void a hold, the request fails with a 503. The checkout stays `Completing`, holding its stock and cart, until recovery settles it, so no money on the card is forgotten.

A checkout left completing is recovered. Say the server stops while a request is paying for a checkout. The checkout would stay `Completing`, holding its cart, with its stock pinned for good. If the money was taken, the capture's webhook finishes the sale straight away, as described above. If not, nothing else knows the request stopped. That's what `CheckoutService.recoverCompletions` is for. It runs every 5 seconds and finds checkouts that began paying more than 5 minutes ago, long after any request would have finished, and asks the processor whether their money was taken, by the checkout's reference.

If the money was taken, which only happens once every hold is pinned, recovery finishes pinning any product that stopped partway, checks out the cart and places the order unless that's already done, and completes the checkout, so inventory sells the stock as usual. If it wasn't, recovery voids any authorization still holding money, unpins the stock, finishing an unpin that stopped partway, and abandons the completion. The checkout is then active again, to be paid for or to expire. If the processor can't say, or can't void a hold, recovery tries again on the next run.

The processor sends what it did as webhooks, as a real vendor does: `PaymentAuthorized`, `PaymentCaptured`, `PaymentVoided` and `PaymentRefunded`, plus `PaymentFailed` for each call it refused. Each call it answers sends exactly one, to the `payment-webhooks` topic, naming the call's idempotency key, as Stripe's events name the request that caused them. `PaymentAuthorized` also names the card. That makes the webhooks a complete record, so the processor's authorizations, captures, refunds and answers are built from them, and they survive a restart as a vendor's would. Checkout passes its ID as the authorization's `reference`, so every event names its checkout. A repeated call sends nothing, because nothing happened again, and it gets the answer the first call's webhook recorded. Only calls about the same thing take turns, as with a vendor, so one checkout's payment never waits for another's. [Running on more than one node](../operating/cluster.md) says how.

## Idempotency

Picture a shopper on a train. They click "Pay", the connection drops, and the page never hears back. Did it go through? The client has no way to know *(inferred)*. So every checkout action is safe to repeat:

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

`Completing` exists so a checkout can't expire or be cancelled while the payment and the cart update are happening. While it's completing, its reservation is pinned, so inventory won't let it lapse or release it either, because its payment may already have been taken.

Cancelling a checkout that was already due records `EXPIRED`, because that's what happened first. Cancelling one that has ended returns it as it is.

Calls that make no sense in a state return `CheckoutCompleting` or `CheckoutClosed`. Calls that only a bug could make, such as completing a checkout that isn't being paid for, throw.

Inventory's `Reservation` has states of its own, in its own language: `Active`, `Pinned`, `Committed`, and `Released` because it was `REQUESTED` or `EXPIRED`. It doesn't know why a checkout ended, so the event log shows that on `CheckoutEnded`.

## Expiry is logical first and physical later

The obvious way to expire a checkout is to set a timer for 10 minutes. The trouble is that timers are late, servers restart, and a timer that never fires leaves stock held forever. So here, a checkout and its reservation both expire at `expiresAt`, 10 minutes after the checkout starts, and no timer has to fire for that to take effect. Everything that reads either one simply checks the time:

| Where | Effect |
|---|---|
| `Checkout.statusAt` | A checkout that's due counts as `Ended(EXPIRED)`, before anything records it |
| `findAvailability`, `findStock` | Count a due reservation's stock as available, without changing anything |
| Finding a cart's checkout | Leaves out one that's due, so the cart can change immediately |
| Changing or checking out the cart | Records its checkout's expiry before letting go of the cart, so a completion that read the clock just before expiry fails rather than taking money |
| `reserve`, `remove` | A hold that has run out doesn't count, so its stock and its holder are free at once, before anything releases it |
| `complete` | Records the expiry of a due checkout and releases its stock |
| `cancel` | Records `EXPIRED` rather than `CANCELLED` for a due checkout |
| Background sweep | `CheckoutService.expireReservations` releases due reservations, a batch at a time, and records due checkouts as expired within 5 seconds |

The sweep reads due checkouts a batch of `Page.SIZE` at a time, soonest to expire first, so it never has to hold a whole backlog at once. Each batch starts after the last checkout of the one before, by when it expires and its ID. So a checkout that another request changed first, such as one being paid for, is skipped instead of read again, and the sweep always finishes. The repository keeps active checkouts indexed by when they expire, so it only reads the ones that are due.

Correctness never depends on the sweep. Its job is to make the records catch up. Queries stay pure reads, so a query never writes. A completing checkout never counts as expired, because `isExpiredAt` is only true for `Active`, and its reservation is pinned for the same reason.

In the shop, when the countdown reaches zero, the page reloads to ask the server, because the two clocks can differ. If the server still has the checkout active, the page asks again every 5 seconds until the server agrees.
