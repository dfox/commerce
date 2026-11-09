# Returns

[← README](../README.md)

An admin can return some or all of an order's items, over as many returns as the order allows. A return touches three things that share no transaction: the order, the stock and the payment processor. `ReturnService` takes it through them as a process manager. The lesson is that **any step can fail or happen twice, so every step must be safe to repeat, and a return must be able to carry on from wherever it stopped**.

## The steps

```
Order: ReturnStarted ──▶ Inventory: StockReturned ──▶ Order: ReturnRestocked
                                                           │
                    Order: ReturnRefunded ◀── Processor: refund
                    or ReturnRefundFailed
```

1. **The order accepts the return.** `Order.startReturn` checks every product and quantity and records `ReturnStarted`, with each line priced at what the order paid. It refuses with `NothingToReturn`, `InvalidReturnQuantity`, `ProductNotInOrder` or `ReturnExceedsPurchase`, which says how many can still come back. This is the only step that can refuse a return, and the only one whose failure reaches the admin.
2. **The stock takes the items back.** `InventoryRepository.returnStock` adds them for every product or none, recording `StockReturned`.
3. **The order records that.** `ReturnRestocked`.
4. **The processor refunds the money**, through the capture that the order recorded when it was placed, as `OrderPlaced.captureId`.
5. **The order records the outcome.** `ReturnRefunded`, or `ReturnRefundFailed` if the card's issuer refused for good.

The order records each step only once it has really happened, so `Order.returns` always says what's left to do, and `Order.recordRestocked` and the rest refuse a step out of order with `UnexpectedReturnStatus`.

## Every step can be repeated

A step can happen and then fail to be recorded, such as when the server stops in between. The next attempt then repeats it, so each one has to be harmless the second time:

| Step | What stops it happening twice |
|---|---|
| Starting the return | Nothing needs to: each request is a new return, and the quantity check stops more coming back than was bought |
| Returning the stock | Each `InventoryItem` remembers the returns it has taken back, and refuses one again with `StockAlreadyReturned`, which `ReturnService` treats as done |
| Refunding | The refund's idempotency key is the return's ID, so the processor returns the first refund rather than paying again |
| Recording a step | The order's version: a second recording conflicts, and the order already shows the step |

`ProductSales` and `RevenueService` count each order and each refund once for the same reason, on the read side.

## Carrying on from where it stopped

`startReturn` takes a return as far as it can straight away. If a step can't happen now, such as a refund while the processor is unavailable, it's published as an error and left, and the admin still gets the order with the return at the step it reached.

`ReturnService.resumeReturns` is background work like `expireReservations`. A `PeriodicJob` runs it every 5 seconds, and it continues every return that isn't finished, from whatever its order last recorded. So a return also finishes after the server restarts part way, which is the kind of recovery that checkout lacks (see known gaps 2 and 3). `testAStepRepeatedAfterAStopDoesNotRestockTwice` and `testAReturnWaitsForAnUnavailableProcessorAndFinishesWhenResumed` show both.

## A refused refund isn't undone

If the processor refuses a refund for good, the return ends as `ReturnRefundFailed`, for a person to sort out, such as by refunding another way. Nothing is undone automatically: the items are physically back, so taking them out of stock again would be wrong. This is why returns teach retrying and resuming more than compensation. Only a temporary failure, `PaymentUnavailable`, is retried.

The fake processor refuses every refund of a payment made with `pm_card_refundFail`, named after Stripe's test card that does the same, and the shop offers it as a test card.

## What's reported

- **Refunds reduce sales and revenue.** `ProductSales` and `RevenueService` take a refund off when they see `ReturnRefunded`, which carries the lines and amount so that neither has to look the return up. A return whose refund failed isn't taken off, because no money went back. Rebuilding the sales picks refunds up from the history like any other event.
- **The admin's orders show each return and its status**, and each line says how many can still come back, from `Order.returnableQuantity`. A return whose refund failed still counts, since its items came back.
