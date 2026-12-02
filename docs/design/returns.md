# Returns

[← README](../../README.md)

Returns look simple from the outside. A customer sends something back, it goes back on the shelf, and they get their money. Under the hood, though, a return touches the order, the stock and the payment processor, and those share no transaction. If the processor is down halfway through, the return can't just roll back.

An admin can return some or all of an order's items, over as many returns as the order allows. Nothing coordinates a return. Instead, each context reacts to the others' events, which is called [choreography](processes.md). What makes that work is accepting that any event can arrive more than once. So every step has to be safe to repeat, and a return has to be able to carry on from wherever it stopped.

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

Let's walk through them in order.

1. The order accepts the return. `Order.startReturn` checks every product and quantity and records `ReturnStarted`, with each line priced at what the order paid. It can refuse with `NothingToReturn`, `InvalidReturnQuantity`, `ProductNotInOrder` or `ReturnExceedsPurchase`, which says how many can still come back. This is the only step that can refuse a return, and it's the only one the admin waits for. The request comes back with the return `STARTED`.
2. Inventory takes the items back. `InventoryService` hears of `ReturnAccepted` and calls `returnStock` for every product or none of them, under a `RestockId` that sales made from the return's ID.
3. Sales records that the items are back. `ReturnService` hears of `StockRestocked` and records `ReturnRestocked`, which publishes `RefundRequested` with the capture the order recorded when it was placed.
4. Payments refunds the money. `RefundService` hears of `RefundRequested`, refunds through the processor, and records the outcome in its `RefundRepository`, which publishes it.
5. Sales records the outcome: `ReturnRefunded`, or `ReturnRefundFailed` if the card's issuer refused for good.

The order only records a step once it has really happened. So `Order.returns` always tells you what's left to do, and `Order.recordRestocked` and the others refuse a step that arrives out of order with `UnexpectedReturnStatus`.

## Every step can be repeated

A subscription only moves on once its handler succeeds. That means an event can be handled again, after a failure or a restart for example. So each step has to be harmless the second time, and here's what makes it so.

| Step | What stops it happening twice |
|---|---|
| Starting the return | The caller sends a `requestId` with each request, and the same one with a retry. The order derives the return's ID from its own ID and the request's, so the same request always means the same return, and no request can reach another order's. Starting a return the order already has returns the order as it is, or is refused with `ReturnRequestReused` if its items differ. If the order changes while the command to start the return is being handled, such as by a copy of the request sent at the same time, it's handled once more on the order as it is now, so the copy finds the return and returns the order |
| Taking the items back | The inventory repository keeps each restock a product has taken back under its own key, and refuses one again with `StockAlreadyReturned`, which `InventoryService` treats as done. The item itself doesn't hold them, so it doesn't grow with every return |
| Refunding | `RefundService` leaves a request alone if its outcome is already recorded, and the refund's idempotency key is the return's ID, so the processor can't pay out twice either |
| Recording a step | `ReturnService` leaves a return alone if it has already moved past the step, and the order's version refuses a second recording. A return that hasn't reached the step yet refuses the event with `UnexpectedReturnStatus`, so it's tried again later and not taken as done, which the test `an event for a step the return hasn't reached is refused so it's tried again rather than dropped` checks |

The read side has the same problem. The sales report counts each sale and refund once, by its place in sales' log, and the revenue total is worked out from the report. To check all of this, the test `every event delivered again changes nothing` handles every event a second time from the beginning, as if the server had restarted, and checks that nothing changes.

## Carrying on after a failure

Payment processors go down. When ours is unavailable, `RefundService` returns an error, and the `payments-from-sales` subscription asks the log to try the event again. It's tried again, a little later each time, until it goes through. If the outage lasts more than about 80 seconds, the event becomes a dead letter, and a person can replay it from the admin page's Dead letters view once the processor is back. [Dead letters](processes.md#dead-letters) explains how that works.

Meanwhile the return simply waits at `RESTOCKED`, the subscription's lag shows on the dashboard, and each failed try is on the operations topic, which the logger logs. The test `a return waits for an unavailable processor and finishes when it is back` walks through it.

## A refused refund isn't undone

Sometimes the processor refuses a refund for good. Maybe the card has been closed. Then payments publishes `RefundRejected`, and the return ends as `ReturnRefundFailed` for a person to sort out, by refunding some other way for example. Nothing is undone automatically. The items really are back on the shelf, so taking them out of stock again would be wrong.

If you want to try this, the fake processor refuses every refund of a payment made with `pm_card_refundFail`. It's named after Stripe's test card that does the same thing, and the shop offers it as one of its test cards.

## What's reported

Refunds come off sales and revenue. The sales take a refund off when they hear of `RefundIssued`, which carries the lines and the amount, so they don't have to look the return up. The revenue total follows. A return whose refund failed isn't taken off, because no money went back.

The admin's orders show each return and its status, and reload every second while any return is unfinished. Each line says how many can still come back, from `Order.returnableQuantity`. A return whose refund failed still counts there, since its items did come back.
