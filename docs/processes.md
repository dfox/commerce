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

Choreography needs events to arrive, but a `SharedFlow` can drop them, and nothing here persists. Real systems solve that with a few patterns, and each is here in small:

| Pattern | What it does | Here |
|---|---|---|
| **Integration events** | Each context publishes a small, stable set of public events, separate from its internal domain events | `SalesIntegrationEvent`, `InventoryIntegrationEvent` and `PaymentsIntegrationEvent`, in each context's `published` package |
| **Transactional outbox** | An event is written in the same step as the change it describes, so neither can happen without the other | Each context's repositories append to its `Outbox` under the same lock as the save, as a database transaction would write both |
| **A relay** | Copies the outbox to the context's log, in order, and marks each event sent only once the log has it | `OutboxRelay`, one per context |
| **A partitioned log** | Holds a context's events as JSON for anyone to read. Events with the same key keep their order. | `EventLog`, with `InMemoryEventLog` working as a Kafka topic with two partitions |
| **Consumer groups** | Each subscriber reads at its own pace, and the log remembers how far each has got | `EventConsumer`, one group per `Subscription` |
| **Idempotent handlers** | An event is marked handled only after it's handled, so it can arrive twice, and handling it twice must be harmless | Each handler checks whether its work has already happened |

**Infrastructure owns the plumbing.** Everything here is in `infrastructure.messaging`, and the domain only knows `IntegrationEvent` and its `key`. Services only see `SubscriptionMonitor`, which reports `MessagingStatus`.

**Each event has a key**, such as its order's ID, and the log keeps events with the same key in order. So a return's `ReturnAccepted` and `RefundIssued` stay in order, while events about different orders can be handled side by side. A failure only holds up its own partition.

**A consumer says what happened, and the log decides what to do.** `Subscription` polls, decodes and handles each record, then calls `acknowledge` or `retryLater`. The retry policy is the log's: a record is tried again 200ms later, then 400ms, and so on, doubling up to 30 seconds. After 10 failures in a row, which is about 80 seconds, the log parks it so that the records behind it can go on, and `EventParked` is logged for a person to look at. A record that can't be decoded fails the same way. A handler that throws is a bug, so it's logged as `SubscriptionHandlerFailed`, and its record is tried again like any other.

**Waking up is only a hint.** A relay waits for its outbox to fill and a subscription for its log to grow, but both also poll every second, so a missed signal costs a second at most, never an event.

**Every domain event is still published as before.** `/events` and the event log in the UI show domain events, which are the detailed, internal record. Each record in a log is logged with its log and position, but isn't streamed to the UI.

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

Choreography is eventually consistent, so the admin page's **Subscriptions** view shows how many events are waiting in each outbox, and for each subscription how far it has got in each partition, its backlog, how many events it has parked, and its latest error. It refreshes every second. Starting a return, or paying for a checkout, shows the counts move and then settle.

## Trade-offs

- **The flow is harder to follow**, because no one place describes it. The diagrams in [Returns](returns.md) and the table above are the price.
- **The dependencies point the other way.** Inventory now reacts to sales' events, so it depends on sales' `published` package, which it never did when sales called it. See [Bounded contexts](contexts.md).
- **Views can be a moment behind.** A return comes back from the request with only its first step done, and stock stays held, not sold, for a moment after a checkout completes.
- **Nothing here survives a restart.** The outboxes, the logs and each group's place in them are in memory, so a restart loses them all. With a database and a broker they'd be durable, and a restarted subscription would carry on from its group's committed position, handling a few events twice, which idempotent handlers make harmless.

## From in memory to Kafka or Pulsar

The messaging is shaped so that a broker can replace the in-memory log without changing the domain, the services or the handlers. Only `infrastructure.messaging` and `Dependencies` would change.

| In memory | Kafka | Pulsar |
|---|---|---|
| `InMemoryOutbox` | An outbox table, written in the same transaction as the aggregate | The same |
| `OutboxRelay` | Debezium reading the outbox table, or a poller | Debezium, or Pulsar's own CDC connector |
| `InMemoryEventLog` with two partitions | A topic per context, partitioned by key | A partitioned topic, or Key_Shared subscriptions |
| `PartitionOffset` | A partition and offset | A `MessageId` |
| A consumer group's committed offsets | `commitSync` for each partition | Acknowledgements, kept by the broker |
| `retryLater` and backoff | Pause the partition and seek back, or a retry topic | Negative acknowledgement with a redelivery backoff |
| Parking after 10 attempts | A dead-letter topic | A dead-letter policy |
| `readAll` for a rebuild | A new consumer group reading from the earliest offset | A reader from `MessageId.earliest` |
| `progress` and the backlog | Consumer lag | Subscription backlog |

Some choices make the move easier:

- **Positions are opaque.** `LogPosition` is only passed back to the log that made it, because a Kafka offset is a number in a partition, and a Pulsar `MessageId` isn't a number at all.
- **The consumer reports outcomes rather than moving a checkpoint.** Kafka and Pulsar retry in different ways, so `Subscription` only says whether a record was handled, and the log carries that out.
- **Records are JSON with a version.** A broker carries bytes, so each context's codec writes its events by hand, as described in [Integration events on the wire](events.md#integration-events-on-the-wire).
- **Status is a backlog.** Both brokers report how far behind a consumer is, but neither has one global position to compare, so the panel shows a backlog and each partition's progress.

What would still need work *(inferred)*: a schema registry or contract tests run across services, consumer rebalancing when a subscription runs on more than one server, and replaying parked records.
