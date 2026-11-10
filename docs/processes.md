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
| **A relay** | Copies an outbox to its topic, in order, and marks each event sent only once the topic has it | `OutboxRelay`, one per outbox |
| **A partitioned log** | Holds a context's events for anyone to read. Events with the same key keep their order. | `EventLog`, with `InMemoryEventLog` working as a Kafka topic with two partitions |
| **Consumer groups** | Each subscriber reads at its own pace, and the log remembers how far each has got | `EventConsumer`, one group per `Subscription` |
| **Idempotent handlers** | An event is marked handled only after it's handled, so it can arrive twice, and handling it twice must be harmless | Each handler checks whether its work has already happened |

**Infrastructure owns the plumbing.** Everything here is in `infrastructure.messaging`, and the domain only knows `IntegrationEvent` and its `key`. Services only see three ports: `SubscriptionMonitor`, which reports `MessagingStatus`, `ServiceLog`, which they report to, and `DomainEventFeed`, which `/events` reads.

**Each event has a key**, such as its order's ID, and the log keeps events with the same key in order. So a return's `ReturnAccepted` and `RefundIssued` stay in order, while events about different orders can be handled side by side. A failure only holds up its own partition.

**A consumer says what happened, and the log decides what to do.** `Subscription` polls, decodes and handles each record, then calls `acknowledge` or `retryLater`. The retry policy is the log's: a record is tried again 200ms later, then 400ms, and so on, doubling up to 30 seconds. After 10 failures in a row, which is about 80 seconds, the log parks it so that the records behind it can go on, and the subscription reports `EventParked` to the operations topic for a person to look at. A record that can't be decoded fails the same way. A handler that throws is a bug, so it's reported as `SubscriptionHandlerFailed`, and its record is tried again like any other.

**Waking up is only a hint.** A relay waits for its outbox to fill, and a subscription asks its consumer to wait for a record to arrive or be due again, as Kafka's `poll` does. Both also poll every second, so a missed signal costs a second at most, never an event.

## Topics

Integration events aren't the only thing on the broker. Everything the application does goes to one of four kinds of topic, which share the same machinery but play different parts. [Events, logging and projections](events.md#every-change-goes-to-a-topic) has the detail.

| Kind | Topics | Key | Carries | Read by |
|---|---|---|---|---|
| **Integration** | `sales`, `inventory`, `payments` | The order, restock or reference | The classes in each context's `published` package | Other contexts, the read models, the logger |
| **Domain events** | `carts`, `checkouts`, `orders`, `products`, `stock` | The aggregate's ID | Each aggregate's events | `/events`, the logger |
| **Webhooks** | `payment-webhooks` | The payment's reference | `PaymentEvent` | `/events`, the logger |
| **Operations** | `operations` | The service's name | `OperationRecord`, written only | The logger |

**The repositories stay the store of record, and topics are copies.** A repository saves an aggregate's events and checks its version, and its outbox carries a copy to the topic. Using the broker as the event store instead would mean no version check per aggregate, since a topic can't refuse a write that conflicts, and loading one cart would mean reading a whole partition. That's a well-known trap, so the two jobs stay apart.

**Every reader is either a group or a follower.** Subscriptions and the logger are consumer groups, so each keeps its place and sees every record at least once. The event log in the UI follows each topic from its newest records with `EventLog.follow`, belonging to no group, because a live view only needs what's happening now.

## Who reacts to what

| Subscription | Reads from | Does |
|---|---|---|
| `inventory-from-sales` | Sales | Takes a return's items back on `ReturnAccepted`, and sells a paid checkout's stock on `CheckoutPaid` |
| `payments-from-sales` | Sales | Refunds on `RefundRequested`, and publishes `RefundSucceeded` or `RefundRejected` |
| `sales-from-inventory` | Inventory | Records that a return is restocked on `StockRestocked`, which publishes `RefundRequested` |
| `sales-from-payments` | Payments | Records a return as refunded, or its refund as failed |
| `product-sales` | Sales | Keeps the [sales read model](events.md#sales-a-read-model-that-can-be-rebuilt), and the revenue total it adds up to, up to date from `SaleRecorded` and `RefundIssued` |

The handlers are ordinary service methods, such as `InventoryService.handle` and `ReturnService.handle`, that return a `Result`, so services stay pure. The subscriptions that call them are in infrastructure, and `Dependencies` wires them up.

## Seeing it lag

Choreography is eventually consistent, so the admin page's **Subscriptions** view shows how many events are waiting in each outbox, and for each subscription how far it has got in each partition, its backlog, how many events it has parked, and its latest error. It refreshes every second. Starting a return, or paying for a checkout, shows the counts move and then settle.

## Trade-offs

- **The flow is harder to follow**, because no one place describes it. The diagrams in [Returns](returns.md) and the table above are the price.
- **The dependencies point the other way.** Inventory now reacts to sales' events, so it depends on sales' `published` package, which it never did when sales called it. See [Bounded contexts](contexts.md).
- **Views can be a moment behind.** A return comes back from the request with only its first step done, and stock stays held, not sold, for a moment after a checkout completes.
- **Nothing here survives a restart.** The outboxes, the topics and each group's place in them are in memory, so a restart loses them all. With a database and a broker they'd be durable, and a restarted subscription would carry on from its group's committed position, handling a few events twice, which idempotent handlers make harmless.

## On Kafka

The messaging is shaped so that a broker can replace the in-memory log without changing the domain, the services or the handlers. `commerce-kafka` does that for Kafka: `KafkaTopics` opens a `KafkaEventLog` for each topic, and `main` hands them to `Dependencies` in place of the in-memory ones when `KAFKA_BOOTSTRAP_SERVERS` is set. Nothing else changes, and every other test still uses the log in memory.

| In memory | On Kafka, as built | On Pulsar, if it were built |
|---|---|---|
| `InMemoryOutbox` | The same, since there's no database. With one, an outbox table written in the same transaction as the aggregate | The same |
| `OutboxRelay` | The same relay. `publish` returns once the broker has the record, from an idempotent producer waiting for every replica. With a database, Debezium reading the outbox table | Debezium, or Pulsar's own CDC connector |
| `InMemoryEventLog` with two partitions | A topic with two partitions, keyed by `TopicSpec.key`, and named with a prefix, such as `commerce.sales` | A partitioned topic, or Key_Shared subscriptions |
| `retention` on the operations topic | `retention.ms` of 7 days | A retention policy |
| `follow` for a live view | A consumer with no group, assigned every partition and seeking near the end | A non-durable reader |
| `TopicServiceLog` | The same, through the shared producer. A report the broker refuses goes to logback | A producer, sending without waiting |
| `PartitionOffset` | The same: a partition and offset | A `MessageId` |
| A consumer group's committed offsets | `commitSync` as each record is acknowledged | Acknowledgements, kept by the broker |
| `retryLater` and backoff | The consumer pauses the partition, and seeks back to the record once it's due | Negative acknowledgement with a redelivery backoff |
| Parking after 10 attempts | A copy on the group's parked topic, such as `commerce.sales.inventory-from-sales.parked`, saying why in its headers | A dead-letter policy |
| `readAll` for a rebuild | A consumer with no group, reading every partition from the start, a poll at a time, up to the end offsets it found first | A reader from `MessageId.earliest` up to the last message ID it found first |
| `progress` and the backlog | The group's place against each partition's end | Subscription backlog |

**The topics are emptied at every start.** The repositories are in memory, so after a restart the topics would hold events about orders and carts that no longer exist, and the subscriptions would park them. `KafkaTopics.open` deletes every topic and group under its prefix first, unless `COMMERCE_KAFKA_RESET=false`.

**A consumer reads every partition itself.** Each group's consumer is assigned every partition rather than joining the group, since one server reads each group, and joining would mean waiting on a rebalance. Kafka's consumer moves past what it returns, so before each poll it seeks back to the group's place, which makes a record that wasn't acknowledged come again, as the contract requires.

Some choices make the move easier:

- **Positions are opaque.** `LogPosition` is only passed back to the log that made it, because a Kafka offset is a number in a partition, and a Pulsar `MessageId` isn't a number at all.
- **The consumer reports outcomes rather than moving a checkpoint.** Kafka and Pulsar retry in different ways, so `Subscription` only says whether a record was handled, and the log carries that out.
- **Logs carry events, not bytes.** Encoding belongs to the log, so a broker's log can use its own format, such as Avro, and the in-memory log needn't encode at all. A record the log can't read still arrives, as an `EventDecodeFailed`, so it's retried and parked rather than lost. See [Integration events on the wire](events.md#integration-events-on-the-wire).
- **One contract for every log.** `EventLogContract`, in `commerce-messaging`'s test fixtures, says what a log must do, partition by partition, so a broker's log can be held to the same rules as the one the other tests use.
- **Status is a backlog.** Both brokers report how far behind a consumer is, but neither has one global position to compare, so the panel shows a backlog and each partition's progress.

What would still need work *(inferred)*: a schema registry with a compatibility rule once the contexts are deployed separately and can't change together, joining consumer groups when a subscription runs on more than one server, replaying parked records, and a database, so that the topics needn't be emptied at every start.
