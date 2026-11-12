# Returns

[← README](../README.md)

An admin can return some or all of an order's items, over as many returns as the order allows. A return touches the order, the stock and the payment processor, which share no transaction. Nothing coordinates it: each context reacts to the others' events, which is [choreography](processes.md). The lesson is that **every event can arrive more than once, so every step must be safe to repeat, and a return carries on from wherever it stopped**.

## The steps

```
admin ─▶ Sales: Order.startReturn ─▶ ReturnStarted ── publishes ReturnAccepted
                                                              │
          Inventory: takes the items back, under the return's RestockId ── publishes StockRestocked
                                                              │
          Sales: records ReturnRestocked ── publishes RefundRequested
                                                              │
          Payments: refunds, keyed by the return ── publishes RefundSucceeded or RefundRejected
                                                              │                  (unavailable: tried again)
          Sales: records ReturnRefunded or ReturnRefundFailed ── publishes RefundIssued
                                                              │
          Reporting: takes the refund off product sales and revenue
```

1. **The order accepts the return.** `Order.startReturn` checks every product and quantity and records `ReturnStarted`, with each line priced at what the order paid. It refuses with `NothingToReturn`, `InvalidReturnQuantity`, `ProductNotInOrder` or `ReturnExceedsPurchase`, which says how many can still come back. This is the only step that can refuse a return, and the only one the admin waits for: the request returns with the return `STARTED`.
2. **Inventory takes the items back.** `InventoryService` hears of `ReturnAccepted` and calls `returnStock` for every product or none, under a `RestockId` that sales made from the return's ID.
3. **Sales records that.** `ReturnService` hears of `StockRestocked` and records `ReturnRestocked`, which publishes `RefundRequested` with the capture that the order recorded when it was placed.
4. **Payments refunds the money.** `RefundService` hears of `RefundRequested`, refunds through the processor, and records the outcome in its `RefundRepository`, which publishes it.
5. **Sales records the outcome.** `ReturnRefunded`, or `ReturnRefundFailed` if the card's issuer refused for good.

The order records each step only once it has really happened, so `Order.returns` always says what's left to do, and `Order.recordRestocked` and the rest refuse a step out of order with `UnexpectedReturnStatus`.

## Every step can be repeated

A subscription only moves on once a handler succeeds, so an event can be handled again, such as after a failure or a restart. Each step is harmless the second time:

| Step | What stops it happening twice |
|---|---|
| Starting the return | The caller sends a `requestId` with each request, and the same one with a retry. The order derives the return's ID from its own ID and the request's, so the same request always means the same return, and no request can reach another order's. Starting a return the order already has returns the order as it is, or is refused with `ReturnRequestReused` if its items differ. If the order changes while the return is being decided, such as by a copy of the request sent at the same time, it's decided once more on the order as it is now, so the copy finds the return and returns the order |
| Taking the items back | The inventory repository keeps each restock a product has taken back under its own key, and refuses one again with `StockAlreadyReturned`, which `InventoryService` treats as done. The item itself doesn't hold them, so it doesn't grow with every return |
| Refunding | `RefundService` leaves a request alone if its outcome is already recorded, and the refund's idempotency key is the return's ID, so the processor can't pay out twice either |
| Recording a step | `ReturnService` leaves a return alone if it has already moved past the step, and the order's version refuses a second recording. A return that hasn't reached the step yet refuses the event with `UnexpectedReturnStatus`, so it's tried again rather than taken as done, which `testAnEventForAStepTheReturnHasntReachedIsRefusedSoItsTriedAgainRatherThanDropped` checks |

The sales report counts each sale and refund once, by its place in sales' log, and the revenue total is worked out from it, for the same reason, on the read side. `testEveryEventDeliveredAgainChangesNothing` handles every event a second time from the beginning, as after a restart, and checks that nothing changes.

## Carrying on after a failure

If the processor is unavailable, `RefundService` returns an error, the `payments-from-sales` subscription asks the log to try the event again, and it's tried again, a little later each time, until it goes through. An outage of more than about 80 seconds makes it a dead letter, for a person to replay from the Subscriptions view once the processor is back. See [Dead letters](processes.md#dead-letters). The return waits at `RESTOCKED`, and the Subscriptions view shows the event in the subscription's backlog, with its latest error. `testAReturnWaitsForAnUnavailableProcessorAndFinishesWhenItIsBack` shows it.

## A refused refund isn't undone

If the processor refuses a refund for good, payments publishes `RefundRejected`, and the return ends as `ReturnRefundFailed` for a person to sort out, such as by refunding another way. Nothing is undone automatically: the items are physically back, so taking them out of stock again would be wrong.

The fake processor refuses every refund of a payment made with `pm_card_refundFail`, named after Stripe's test card that does the same, and the shop offers it as a test card.

## What's reported

- **Refunds reduce sales and revenue.** The sales take a refund off when they hear of `RefundIssued`, which carries the lines and amount so that they don't have to look the return up, and the revenue total follows. A return whose refund failed isn't taken off, because no money went back.
- **The admin's orders show each return and its status**, and reload every second while any return is unfinished. Each line says how many can still come back, from `Order.returnableQuantity`. A return whose refund failed still counts, since its items came back.
