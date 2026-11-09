# Processes across contexts

[← README](../README.md)

Some work crosses [bounded contexts](contexts.md) that share no transaction, such as buying a cart, which touches sales, inventory and payments. There are two ways to run such work, and the application uses both, so that they can be compared.

| | Orchestration | Choreography |
|---|---|---|
| **Who drives it** | One service calls each context in turn | Nothing does: each context reacts to the others' events |
| **Used for** | [Starting and completing a checkout](checkout.md) | [Returns](returns.md), selling stock once a checkout is paid for, and reporting |
| **Why** | The shopper is waiting for the answer, such as "your items are held" or "your card was declined" | Nobody is waiting, so the work can finish a moment later |
| **Where the flow is** | In one place, `CheckoutService` | Spread across the contexts, and shown by the events they publish |
| **Dependencies** | The orchestrator depends on every context it calls | The context that reacts depends on the events of the one that publishes them |

## Choreography's building blocks

Choreography needs events to arrive, but a `SharedFlow` can drop them, and nothing here persists. Real systems solve that with four patterns, and each is here in small:

| Pattern | What it does | Here |
|---|---|---|
| **Integration events** | Each context publishes a small, stable set of public events, separate from its internal domain events | `SalesIntegrationEvent`, `InventoryIntegrationEvent` and `PaymentsIntegrationEvent`, in each context's `published` package |
| **Transactional outbox** | An event is written in the same step as the change it describes, so neither can happen without the other | Each context has one `InMemoryOutbox`. Its repositories append to it under the same lock as the save, as a database transaction would write both. |
| **Catch-up subscriptions** | A consumer reads the outbox from its checkpoint, and moves the checkpoint on only after handling an event, so every event arrives at least once | `Subscription` |
| **Idempotent handlers** | Because an event can arrive twice, handling it twice must be harmless | Each handler checks whether its work has already happened |

**The flow is only a hint.** A subscription waits for the outbox's `head` to move, but also polls every second, so a missed signal costs a second at most, never an event.

**A failure is tried again.** A handler that returns an error, such as when the processor is unavailable, leaves the checkpoint where it is, and the event is tried again 200ms later, then 400ms, and so on, doubling up to 30 seconds. After 10 failures in a row, which is about 80 seconds, the event is parked so that the events behind it can go on, and `EventParked` is logged for a person to look at. A real system would put it on a dead-letter queue.

**Every domain event is still published as before.** `/events` and the event log in the UI show domain events, which are the detailed, internal record. Integration events are logged, with their position in their outbox, but aren't streamed to the UI.

## Who reacts to what

| Subscription | Reads from | Does |
|---|---|---|
| `inventory-from-sales` | Sales | Takes a return's items back on `ReturnAccepted`, and sells a paid checkout's stock on `CheckoutPaid` |
| `payments-from-sales` | Sales | Refunds on `RefundRequested`, and publishes `RefundSucceeded` or `RefundRejected` |
| `sales-from-inventory` | Inventory | Records that a return is restocked on `StockRestocked`, which publishes `RefundRequested` |
| `sales-from-payments` | Payments | Records a return as refunded, or its refund as failed |
| `product-sales` | Sales | Keeps the [sales read model](events.md#sales-a-read-model-that-can-be-rebuilt) up to date from `SaleRecorded` and `RefundIssued` |
| `revenue` | Sales | Keeps the revenue total up to date from the same events |

The handlers are ordinary service methods, such as `InventoryService.handle` and `ReturnService.handle`, that return a `Result`, so services stay pure. The subscriptions that call them are in infrastructure, and `Dependencies` wires them up.

## Seeing it lag

Choreography is eventually consistent, so the admin page's **Subscriptions** view shows each subscription's checkpoint, the head of the outbox it reads, how far behind it is, how many events it has parked, and its latest error. It refreshes every second. Starting a return, or paying for a checkout, shows the counts move and then settle.

## Trade-offs

- **The flow is harder to follow**, because no one place describes it. The diagrams in [Returns](returns.md) and the table above are the price.
- **The dependencies point the other way.** Inventory now reacts to sales' events, so it depends on sales' `published` package, which it never did when sales called it. See [Bounded contexts](contexts.md).
- **Views can be a moment behind.** A return comes back from the request with only its first step done, and stock stays held, not sold, for a moment after a checkout completes.
- **Nothing here survives a restart.** The outboxes and checkpoints are in memory, so a restart loses both. With a database they'd be durable, and a restarted subscription would carry on from its saved checkpoint, handling a few events twice, which idempotent handlers make harmless.
