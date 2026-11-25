# Processes across contexts

[← README](../README.md)

Some work crosses [bounded contexts](contexts.md) that share no transaction. Buying a cart is the obvious example: it touches sales, inventory and payments, and there's no single database commit that covers all three. There are two common ways to run work like that, orchestration and choreography. The application uses both, so you can compare them side by side.

| | Orchestration | Choreography |
|---|---|---|
| Who drives it | One service calls each context in turn | Nothing does: each context reacts to the others' events |
| Used for | [Starting and completing a checkout](checkout.md) | [Returns](returns.md), selling stock once a checkout is paid for, and reporting |
| Why | The shopper is waiting for the answer, such as "your items are held" or "your card was declined" | Nobody is waiting, so the work can finish a moment later |
| Where the flow is | In one place, `CheckoutService` | Spread across the contexts, and shown by the events they publish |
| Dependencies | The orchestrator depends on every context it calls | The context that reacts depends on the events of the one that publishes them |

## Choreography's building blocks

Choreography only works if every event arrives, even at a reader that's fallen behind or has just restarted. Real systems manage that with a handful of patterns, and each one is here in a small form:

| Pattern | What it does | Here |
|---|---|---|
| Integration events | Each context publishes a small, stable set of public events, separate from its internal domain events | `SalesIntegrationEvent`, `InventoryIntegrationEvent` and `PaymentsIntegrationEvent`, in each context's `published` package |
| The log as the store | An event is saved by writing it to its topic, so there's no separate store for it to be copied from, and nothing to lose in between. An integration event is published in the same transaction as the change that causes it | `StreamsAggregates`, whose topology writes one aggregate's event to its own topic, and a spec's `Publication`, which writes what it tells other contexts alongside |
| A partitioned log | Holds a context's events for anyone to read. Events with the same key keep their order. | `EventLog`, which `KafkaEventLog` makes a Kafka topic with 12 partitions |
| Consumer groups | Each subscriber reads at its own pace, and the log remembers how far each has got | `EventConsumer`, one group per `Subscription` |
| Idempotent handlers | An event is marked handled only after it's handled, so it can arrive twice, and handling it twice must be harmless | Each handler checks whether its work has already happened |

Infrastructure owns the plumbing. Everything here is in `infrastructure.messaging`, and all the domain knows about is `IntegrationEvent` and its `key`. The services only see four ports: `SubscriptionMonitor`, which reports `MessagingStatus`; `ServiceLog`, which they report to; `DomainEventFeed`, which `/events` reads; and `DeadLetterReplayer`, which hands a dead letter's record to its subscription again.

Each event has a key, such as its order's ID, and the log keeps events with the same key in order. So a return's `ReturnAccepted` and `RefundIssued` stay in order, while events about different orders can be handled side by side. A failure only holds up its own partition.

A consumer says what happened, and the log decides what to do about it. `Subscription` polls, decodes and handles each record, then calls `acknowledge` or `retryLater`. The retry policy belongs to the log. A record is tried again 200ms later, then 400ms, and so on, doubling up to 30 seconds. After 10 failures in a row, which is about 80 seconds, the log sets it aside as a dead letter so the records behind it can go on. The subscription reports `EventDeadLettered` to the operations topic and records a `DeadLetter` for a person to look at, as [Dead letters](#dead-letters) describes. A record that can't be decoded fails the same way.

A subscription handles its partitions at the same time. A poll brings each partition's records as a list of their own, and each list is handled in order, so a failure still stops only the records behind it in its own partition. Most of a handler's time is spent waiting for its saves, so handling one partition after another meant waiting for one save at a time. Under heavy load on three nodes on 2026-11-15, `inventory-from-sales` handled about 50 events a second that way, falling to 15 as the CPU filled. Handled together, it kept up at 80 shoppers a second, which keeps a paid checkout's stock held for seconds rather than minutes before it's sold. The handlers allow for it, since each saves through repositories that check every change against its aggregate's version.

A handler that throws is a bug, so it's reported as `SubscriptionHandlerFailed`, and its record is tried again like any other. If polling or acknowledging throws instead, because the broker restarted for example, the run is reported as `SubscriptionRunFailed` and the subscription carries on after a pause, reading again whatever it hadn't acknowledged.

Waking up is only a hint. A subscription asks its consumer to wait for a record to arrive or come due again, as Kafka's `poll` does, and also polls every second anyway. So a missed signal costs a second at most, never an event.

## Topics

Integration events aren't the only thing on the broker. Everything the application does goes to one of five kinds of topic. They share the same machinery but play different parts. [Events, logging and projections](events.md#every-change-goes-to-a-topic) goes into more detail.

| Kind | Topics | Key | Carries | Read by |
|---|---|---|---|---|
| Integration | `sales`, `inventory`, `payments` | The order, restock or reference | The classes in each context's `published` package | Other contexts, the read models, the logger |
| Domain events | `carts`, `checkouts`, `orders`, `products`, `attributes`, `product-families`, `showcases`, `stock`, `reservations` | The aggregate's ID | Each aggregate's events | `/events`, the logger, except `attributes`, `product-families`, `showcases` and `reservations`, which only the logger reads |
| Webhooks | `payment-webhooks` | The payment, authorization or capture the call was about | `PaymentEvent` | Sales, which finishes a sale from its capture, `/events`, the logger |
| Dead letters | `dead-letters` | The dead letter's ID | `DeadLetterEvent`: each record a subscription gave up on, and what a person did about it | The admin page, the logger |
| Operations | `operations` | The service's name | `OperationRecord`, written only | The logger |

The topics are the store of record. Every aggregate is saved as its events in its topic, through Kafka Streams, as [How a save works](#how-a-save-works) explains. The fake payment processor keeps its records the same way: each call it answers sends exactly one webhook, which is how the call is saved.

Using a broker as an event store has two well-known problems. The first is that a topic can't refuse a write that conflicts. So a save doesn't write to the topic itself. It sends the change as a command, and the Streams task that owns the aggregate's partition checks it against the aggregate in its store, one command at a time, before writing it. The second is that loading one aggregate would mean reading a whole partition. So nothing is ever loaded from its events. The task keeps each aggregate as it is, and writes it to a state topic, which every node reads into a copy of its own.

So reads are local, and a moment behind. A save returns once its own node's copy shows the change, so a shopper sees what they saved. What a read can miss is a change saved a moment ago on another node, and a handler can hear of a change before its node's copy shows everything the change depends on. A handler that finds the state it needs isn't there yet refuses the event, and it's tried again a moment later, as any failure is *(inferred)*.

Every reader is either a group or a follower. Subscriptions and the logger are consumer groups, so each keeps its place and sees every record at least once, and the group shares a topic's partitions out between the nodes. The event log in the UI follows each topic from its newest records with `EventLog.follow`, belonging to no group, because a live view only needs what's happening now.

## Who reacts to what

| Subscription | Reads from | Does |
|---|---|---|
| `inventory-from-sales` | Sales | Takes a return's items back on `ReturnAccepted`, and sells a paid checkout's stock on `CheckoutPaid` |
| `payments-from-sales` | Sales | Refunds on `RefundRequested`, and publishes `RefundSucceeded` or `RefundRejected` |
| `sales-from-inventory` | Inventory | Records that a return is restocked on `StockRestocked`, which publishes `RefundRequested` as it's saved |
| `sales-from-payments` | Payments | Records a return as refunded, or its refund as failed |
| `sales-from-payment-webhooks` | The processor's webhooks | Finishes a sale on `PaymentCaptured` if the request that paid didn't, such as when the server stopped. See [Completing](checkout.md#completing). |

The handlers are ordinary service methods, such as `InventoryService.handle` and `ReturnService.handle`, that return a `Result`, so the services stay pure. Most read another context's integration events. `sales-from-payment-webhooks` is the odd one out. It reads the processor's webhooks, the way a real shop's webhook endpoint hears from the vendor, which is why a `Subscription` takes any kind of event. The subscriptions that call the handlers are in infrastructure, and `Dependencies` wires them up. The [sales read model](events.md#sales-a-read-model-that-can-be-rebuilt) reads sales too, but it's a Kafka Streams topology rather than a subscription.

## Telling other contexts

A checkout or an order changes in sales, and inventory and payments need to hear about some of those changes. Say a shopper pays: the checkout completes, and inventory has to sell the stock it held. The usual worry is the gap between saving the change and publishing it. If the save happens and the publish doesn't, inventory never hears, and the stock stays held for good. If the publish happens and the save doesn't, inventory sells stock for a checkout that was never paid for.

There's no gap here. Each spec that tells other contexts something has a `Publication`, which gives the integration event for an event, with `CheckoutEvent.integrationEventFor` or `OrderEvent.integrationEventFor`. The task writes it to `sales` in the same transaction as the event, the aggregate's state and the reply to the save. Readers read only what a committed transaction wrote, so an integration event is published exactly once, and only for an event that was saved. If you've used the outbox pattern, the transaction does the outbox's job.

An event has to carry everything its integration event needs, since the integration event is made from the event alone. So `CheckoutCompleted` carries its `reservationId`, for `CheckoutPaid`, and `ReturnRestocked` carries its `captureId` and amount, for `RefundRequested`.

Inventory and payments publish the same way, since a finished restock and a refund's outcome are only ever saved to their context's own integration topic. Saving one is publishing it.

`CheckoutPaid` and `SaleRecorded` come from different aggregates, so they can arrive in either order. Nothing relies on their order *(inferred)*.

## Seeing it lag

Choreography is eventually consistent, and it's much easier to believe that when you can watch it happen. Start the shop with `--telemetry`, and Grafana's dashboard shows each subscription's lag, the most records it has still to handle in any one partition, beside the sales report's and the aggregates'. Start a return, or pay for a checkout, and you'll see them rise and then settle. [Telemetry](telemetry.md) explains where the figures come from. The admin page's Dead letters view shows what each subscription gave up on.

## Following a request

Say a shopper writes in to say they paid and their order never showed up. Each aggregate's events share its ID, so we can follow their checkout through the `checkouts` topic. But paying for a checkout does far more than change the checkout. Sales tells inventory, inventory sells the stock, the processor sends its webhooks, and anything refused along the way goes to the operations topic, which no aggregate's ID ties to. What we want is everything one request caused, wherever it ended up.

So every request is handled with a `CorrelationId`, and every record it leads to carries it, in the `commerce.correlation-id` header. We call it a correlation ID rather than a request ID because not all work starts with a request. A periodic job's run, or a subscription handling a record that has no ID, gets one of its own, and it ties together what that work did in the same way. It's not a field in the events. An event says what changed, and many have no request behind them at all, such as those a periodic job makes. The ID rides in the coroutine context instead, so the domain and the services never see it, and infrastructure picks it up wherever it writes:

| Where | What it does with the ID |
|---|---|
| `correlateRequests` in `commerce-app` | Takes the request's `X-Correlation-ID` if it's a UUID, or makes one, handles the request with it, and sends it back |
| `StreamsAggregates` | Sends it with each command and payment call |
| `AggregatesTopology.written` | Copies it from the command onto everything the command writes: the event, the state, the `Publication`, the webhook and the reply |
| `KafkaEventLog.publish` | Writes it on every record published in it, such as a service's error on the operations topic, and reads it back into `LogRecord.correlationId` |
| `Subscription` | Handles each record in its record's ID, so what a handler saves carries it too, or in a new one if the record has none |
| `PeriodicJob` | Gives each run an ID of its own |
| `EventLogger` | Puts it in each line's JSON as `correlationId` |

The subscriptions are what make it reach across contexts. When the shopper pays, `CheckoutPaid` goes to `sales` with their request's correlation ID, and `inventory-from-sales` handles it with that ID, so the `StockCommitted` it saves carries it as well. A replayed dead letter is handled with its record's ID too, so its outcome joins the request that first caused it, not the admin's replay.

The client can choose the ID, as long as it's a UUID, since the case where it's most needed is the request that never got an answer, like a shopper who clicks "Pay" and loses their connection. A client that makes the ID before it sends knows it either way. Anything else in the header is replaced, so every ID in the topics is one we can read back.

There's no way yet to look one up other than searching the logs, since Kafka can't find records by a header. The plan's [#79](../PLAN.md) has what's still open, and [#80](../PLAN.md) records who acted in the same way.

## Dead letters

A record that a subscription fails to handle 10 times is set aside, so the records behind it can go on. It's never replayed automatically. Something failed ten times in a row, so a person should look at why first. The admin page's Dead letters view lists every dead letter that's waiting, oldest first, with its subscription, the event's type, where the record is, and why it failed.

A dead letter is an aggregate. `DeadLetter`, in `domain.operations.deadletter`, is saved on the dead-letters topic like any other aggregate, so it survives a restart and every decision about it is kept. It goes from waiting to replayed or dismissed. A replay that fails is recorded too, and leaves it waiting with the new reason. Operations sits outside the four contexts, since it's about running the application and not about the business.

It holds where the record is, not a copy of it. The source topics keep every record, so a replay reads the record fresh with `EventLog.read` and decodes it with whatever code is running at the time. That's what makes it possible to replay a record that couldn't be read before, such as one written with a schema this version doesn't know, once a version that does know it is deployed.

A replay goes through the subscription's own handler. `DeadLetterService.replay` hands the record to the subscription that gave up on it, once, through the `DeadLetterReplayer` port, which `Messaging` implements. It isn't published again, because then every other group would get it a second time. Each handler already checks the current state, because any event can arrive twice. So a record that no longer fits is refused, and the admin sees why:

| Subscription | What a late replay does |
|---|---|
| `inventory-from-sales` | Committing a committed reservation does nothing, and a pinned one can't be released, so a paid one is still there to commit. A restock is keyed by its `RestockId`, so it happens once. |
| `payments-from-sales` | A reference that already has a refund is left alone, and the processor's idempotency key keeps it from paying twice |
| `sales-from-inventory`, `sales-from-payments` | A return that has passed the event's step was handled before, so it's left alone. One that hasn't reached it yet refuses the event, so it's tried again rather than dropped. |

A dead letter stops its process where it is. Each step of a return is caused by the one before, so nothing after a dead letter can have happened yet, and replaying it carries the process on. To keep records with the same key in order, a dead letter can't be replayed while an older one from the same subscription with the same key is still waiting.

Nothing is undone. A replay never tries to make up for anything. If the business needs putting right, such as refunding an order whose stock is gone, that's a separate change for a person to make, and the dead letter is dismissed with a reason saying so.

A subscription's dead letters can also be replayed together, oldest first. That's handy after an outage, or once a fix for whatever made them fail is deployed. One that fails again holds back the others with its key, and they stay waiting.

Why a record failed decides what fixes it:

- It couldn't be read. A reader in one build knows every schema it has recorded, so this means the record came from a newer version, after a rollback for example. Deploy a version that knows the schema, and replay.
- It was read, but the handler refused it. The fix belongs in the code. Either the handler is wrong, or it needs a mapping that turns an older meaning of the event into the current one, which the replay then goes through. The stored record is never edited, since events are kept for good.
- Its meaning changed but not its shape. Nothing fails, so there's no dead letter at all. That has to be caught before deploying, by treating any change to a published event as a contract change ([#25 in the plan](../PLAN.md#25-a-change-in-what-an-event-means-isnt-caught)).

## Trade-offs

Choreography isn't free. The flow is harder to follow, because no one place describes it. The diagram in [Returns](returns.md) and the tables above are what we pay to make up for that.

The dependencies point the other way. Inventory reacts to sales' events, so it depends on sales' `published` package. With orchestration, sales would depend on inventory instead. [Bounded contexts](contexts.md) has more on this.

Views can be a moment behind. A return comes back from the request with only its first step done, and stock stays held, not sold, for a moment after a checkout completes.

Everything survives a restart. Kafka Streams rebuilds each node's stores and copies from their changelogs and state topics, and the sales report its counts. Each subscription carries on from its group's committed position and handles a few events twice, which the idempotent handlers make harmless.

A position can be kept and read from. `publish` says where a record went. A `LogPosition` can be written as text and read back by its own log with `positionOf`, and `readAll(after)` reads only what came after a set of positions, one for each stream, such as a partition. That's what lets a read model remember how far through a topic it has got, and catch up from there.

## How a save works

A save goes through Kafka Streams, which does for the application what it would otherwise do by hand: keeping a copy of a topic, remembering how far it got, letting one change at a time through for each aggregate, and fencing off a node that has lost its partitions.

A save is the event the service proposes, and the repository answers with the domain's own errors. `StreamsAttributeRepository`, for example, sends the event as a command to the `attributes-commands` topic, keyed by the attribute's ID, and waits. In `AggregatesTopology`, the task that owns that partition checks it against the attribute in its store: a creation for an attribute that exists is `AttributeAlreadyExists`, a change to one that doesn't is `AttributeNotFound`, and a change that doesn't follow on from its version is `AttributeVersionConflict`. A task handles its partition's commands one at a time, so that's all the locking a save needs.

An accepted command is written to the `attributes` topic, which is the record of truth, with the attribute after it to `attributes-state` and a reply to the `replies` topic. Streams commits those, the task's store and its place among the commands in one transaction. So a save is never half made, and a node that has lost the partition can't save to it, because Streams fences off its transaction.

Every node reads `attributes-state` into a global table, so any node answers a read, or a page of the list, from its own copy. The list is a set of keys in that table, written so they sort oldest first. Every node also reads the replies, and hands each to whichever of its saves is waiting for it. A save then waits until its own node's copy shows the change, so a read straight after it sees it. A save that conflicts waits too, until its node's copy shows the version it conflicted with. A checkout that two finishers complete at once is why: the one that loses reads the checkout to see that the other completed it, and it mustn't find it still being paid for.

Products show what else an aggregate can ask of its task. A SKU must be unique, which no one product could check. But `newId` makes each product's ID go to its SKU's partition, so the one task that handles that partition's commands sees every product with that SKU, and keeps the SKUs it has given out in its store. A second product with a SKU that's taken is refused with `DuplicateSku`, even when two nodes try at once, with no lock. And since every cart read shows each product as it was when it was added, a product keeps its history: every event and every version goes to `products-state` too, so `findVersion` and the admin's history read them from the node's own copy.

Carts show two more. An expired cart is removed rather than changed, so `CartSpec` says which event removes it, and its task takes the cart, its place in the list and its events out of the state topic, keeping only that its ID was used, so a new cart can't take it. And carts are where a bug would hurt most, so an event the aggregate refuses, which only a bug could propose, is replied to as refused, and the save fails with that bug. It isn't thrown inside the topology, since that would stop every aggregate's saves with it.

Checkouts and orders show what else a command can do: tell other contexts in the same breath, as [Telling other contexts](#telling-other-contexts) explains. A checkout's version check is what lets only one request begin paying for it: two requests that both try are two commands at the same version, and the task accepts the first.

Stock and reservations need something different. Many checkouts change one product's stock at once, and none of them should fail just because another got there first, so stock doesn't take events at a version. `StockSpec.commands` is a `CommandSpec`: a save sends the `StockChange` itself, and the task runs it on the product's stock as its store holds it, with `Handle` in place of `Decide`. A product's changes take turns in its task, so each hold is checked against the stock the one before it left, and a refusal such as `InsufficientStock` comes back in the reply as the domain's own error. A reservation is saved as an event, but its holder may have only one open at a time, which no one reservation could check. So `newId` puts a holder's reservations in one partition, as a product's ID goes with its SKU, and the task keeps a note of each holder's latest reservation in its store. `refusalOf` reads the note and refuses a new reservation with `ActiveReservationExists` while the last one is open. A restock that a product took back is a note in its task in the same way, so the same restock can't come back twice. A finished restock is only ever created, so a second one is refused as one that exists.

Refunds and dead letters need nothing new, apart from one count. The Dead letters view, and the dashboard, show how many are waiting from each subscription, and shouldn't read them all to say so. A subscription's dead letters share a partition, since `newId` makes their IDs to, so the task keeps the count, as `countsOf` tells it to, and writes each change of it to the state topic, where every node reads it.

The fake payment processor isn't an aggregate, so it has a part of the topology to itself. Its rules, in `FakeProcessorRules` in `commerce-fakepayments`, decide each call from what's recorded about its payment, which they read through `PaymentRecords`. `StreamsPaymentProcessor` sends each call to its payment's partition, and the task that owns it runs the rules on the records in its store, sends the webhook to `payment-webhooks`, and answers, all in one transaction. A call repeated with the same idempotency key gets the first one's answer, as a vendor's would.

A node's tasks move when it stops. `StreamsAggregates` leaves the group as it closes, which Streams doesn't do by default, so another node takes its tasks over at once, and a node that dies loses them after 10 seconds.

The cost is the wait. A save goes through a topic, a task and a transaction before it's answered, so the topology commits every 10 milliseconds, where Streams would otherwise wait 100. `StreamsAggregates` runs it all on each node, starting before the node seeds, since seeding saves attributes. The tests of each Streams repository run it on the broker, and the service tests run the same topology in-process, as [Build and test](build-and-test.md#tests) explains.

## On Kafka

The messaging is shaped so that a broker plugs in without changing the domain, the services or the handlers. `commerce-kafka` does that for Kafka. `KafkaTopics` opens a `KafkaEventLog` for each topic, and `main` hands them to `Dependencies`, along with `StreamsAggregates`, which runs every aggregate, and which `Dependencies` builds each Streams repository and the payment processor on, as in `StreamsCartRepository(aggregates)`, `StreamsProductSalesReport`, an `OpenSearchIndex` that the product search keeps products in, and an `S3PhotoStore` that keeps photos' files, since nodes share both. `main` finds the servers from `KAFKA_BOOTSTRAP_SERVERS`, `OPENSEARCH_URL` and `S3_URL`, with `S3_ACCESS_KEY` and `S3_SECRET_KEY`, and refuses to start without them.

The table compares what the port asks for with how Kafka gives it, and with what Pulsar would use if someone built it:

| The port | On Kafka, as built | On Pulsar, if it were built |
|---|---|---|
| `publish` | Returns once the broker has the record, from an idempotent producer that waits at most 1ms to batch, and then for every replica | A producer, sending and waiting |
| `EventLog`, split into streams by `streamOf` | A topic with 12 partitions, keyed by `TopicSpec.key`, and named with a prefix, such as `commerce.sales`. The log picks each record's partition with the same hash as Kafka's default partitioner, so `streamOf` and where a record lands can't disagree. | A partitioned topic, or Key_Shared subscriptions |
| What the operations topic keeps | `retention.ms` of 7 days. Every other topic keeps its records for good, since the topics are the application's store, and the setting is applied again to a topic that's kept from an earlier run | A retention policy |
| `follow` for a live view | A consumer with no group, assigned every partition and seeking near the end | A non-durable reader |
| `TopicServiceLog` | The same, through the shared producer. A report the broker refuses goes to logback | A producer, sending without waiting |
| `PartitionOffset` | The same: a partition and offset | A `MessageId` |
| A consumer group | Joins the group, named for the group and the topic, which shares the partitions out between the nodes | A Shared or Key_Shared subscription |
| A consumer group's committed offsets | `commitSync` as each record is acknowledged | Acknowledgements, kept by the broker |
| `retryLater` and backoff | The consumer pauses the partition, and seeks back to the record once it's due | Negative acknowledgement with a redelivery backoff |
| A dead letter after 10 attempts | The group commits past it, leaving the record in its topic, and the subscription records a `DeadLetter` with its position | A dead-letter policy |
| `read` for a replay | A consumer in no group, assigned the record's partition and seeking to its offset | Reading a message by its `MessageId` |
| `readAll` for a rebuild | A consumer with no group, reading every partition from the start, a poll at a time, up to the end offsets it found first | A reader from `MessageId.earliest` up to the last message ID it found first |
| `progress` and the backlog | The group's place against each partition's end | Subscription backlog |

The topics are kept between starts, since they're where everything is saved. The broker keeps its data in a volume, which outlives `docker compose down`. `./reset.sh` deletes every topic and group under the prefix, Kafka Streams' own included, and the search's index, for a fresh start, and the next start makes the seed data again. The index has to go too. A rebuild only writes products, so an index kept across a reset would still find the products from before it, and the services would leave them out of the list, which would show pages with gaps. A server never resets on its own, since with several nodes one would delete the topics from under the others.

A node is one member of each group. Its consumers join their groups, and Kafka shares each topic's partitions out between the members, as [Running as a cluster](cluster.md#background-work) explains. A log hands out one consumer for each group, however often it's asked, since a member that stopped polling would hold up the group's rebalances until Kafka gave up on it. Kafka's consumer moves past whatever it returns, so before each poll it seeks back to the group's place. That way a record that wasn't acknowledged comes round again, as the contract requires.

What's never delivered counts as handled. Kafka Streams writes in transactions, and each one leaves a commit marker in every partition it wrote to, which takes up an offset but is never delivered. When a poll finds only those past the group's place, the consumer commits past them, and acknowledging a record passes over any before it.

A save writes one aggregate's change, and what it tells other contexts, and nothing else. An aggregate is the only boundary the application keeps consistent all at once, and Kafka Streams' transaction covers one command to one aggregate. A change that spans aggregates, such as buying a cart, stays a process of separate saves.

A few choices keep the messaging broker-neutral:

- Positions are opaque. A `LogPosition` is only ever passed back to the log that made it, because a Kafka offset is a number in a partition, while a Pulsar `MessageId` isn't a number at all.
- The consumer reports outcomes and doesn't move a checkpoint itself. Kafka and Pulsar retry in different ways, so `Subscription` only says whether a record was handled, and the log carries that out.
- Logs carry events, not bytes. Encoding belongs to the log, so a broker's log can use its own format, such as Avro, and nothing outside it sees the bytes. A record the log can't read still arrives, as an `EventDecodeFailed`, so it's retried and set aside as a dead letter instead of being lost. See [Integration events on the wire](events.md#integration-events-on-the-wire).
- There's one contract for every log. `EventLogContract`, in `commerce-messaging`'s test fixtures, says what a log must do, partition by partition, so another broker's log would be held to the same rules as Kafka's.
- Status is a backlog. Both brokers report how far behind a consumer is, but neither has one global position to compare against, so the panel shows a backlog and each partition's progress.

What would still need work *(inferred)* is a schema registry with a compatibility rule, once the contexts are deployed separately and can no longer change together.
