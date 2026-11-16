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
| The log as the store | An event is saved by writing it to its topic, so there's no separate store for it to be copied from, and nothing to lose in between. An integration event is published afterwards from the topic of the change that causes it | `EventSourcedRepository` and `AggregateLog`, which write one aggregate's event to its own topic, and `IntegrationEventTranslator`, which publishes what it tells other contexts |
| A partitioned log | Holds a context's events for anyone to read. Events with the same key keep their order. | `EventLog`, which `KafkaEventLog` makes a Kafka topic with 12 partitions |
| Consumer groups | Each subscriber reads at its own pace, and the log remembers how far each has got | `EventConsumer`, one group per `Subscription` |
| Idempotent handlers | An event is marked handled only after it's handled, so it can arrive twice, and handling it twice must be harmless | Each handler checks whether its work has already happened |

Infrastructure owns the plumbing. Everything here is in `infrastructure.messaging`, and all the domain knows about is `IntegrationEvent` and its `key`. The services only see four ports: `SubscriptionMonitor`, which reports `MessagingStatus`; `ServiceLog`, which they report to; `DomainEventFeed`, which `/events` reads; and `DeadLetterReplayer`, which hands a dead letter's record to its subscription again.

Each event has a key, such as its order's ID, and the log keeps events with the same key in order. So a return's `ReturnAccepted` and `RefundIssued` stay in order, while events about different orders can be handled side by side. A failure only holds up its own partition.

A consumer says what happened, and the log decides what to do about it. `Subscription` polls, decodes and handles each record, then calls `acknowledge` or `retryLater`. The retry policy belongs to the log. A record is tried again 200ms later, then 400ms, and so on, doubling up to 30 seconds. After 10 failures in a row, which is about 80 seconds, the log sets it aside as a dead letter so the records behind it can go on. The subscription reports `EventDeadLettered` to the operations topic and records a `DeadLetter` for a person to look at, as [Dead letters](#dead-letters) describes. A record that can't be decoded fails the same way.

A subscription handles its partitions at the same time. A poll brings each partition's records as a list of their own, and each list is handled in order, so a failure still stops only the records behind it in its own partition. Most of a handler's time is spent waiting for its saves, so handling one partition after another meant waiting for one save at a time. Under heavy load on three nodes on 2026-11-15, `inventory-from-sales` handled about 50 events a second that way, falling to 15 as the CPU filled. Handled together, it kept up at 80 shoppers a second, which keeps a paid checkout's stock held for seconds rather than minutes before it's sold. The handlers allow for it, since each saves through repositories that lock and check versions, and a translator publishes each source partition to the same partition of sales, so a second copy still comes straight after the first.

A handler that throws is a bug, so it's reported as `SubscriptionHandlerFailed`, and its record is tried again like any other. If polling or acknowledging throws instead, because the broker restarted for example, the run is reported as `SubscriptionRunFailed` and the subscription carries on after a pause, reading again whatever it hadn't acknowledged.

Waking up is only a hint. A subscription asks its consumer to wait for a record to arrive or come due again, as Kafka's `poll` does, and also polls every second anyway. So a missed signal costs a second at most, never an event.

## Topics

Integration events aren't the only thing on the broker. Everything the application does goes to one of five kinds of topic. They share the same machinery but play different parts. [Events, logging and projections](events.md#every-change-goes-to-a-topic) goes into more detail.

| Kind | Topics | Key | Carries | Read by |
|---|---|---|---|---|
| Integration | `sales`, `inventory`, `payments` | The order, restock or reference | The classes in each context's `published` package | Other contexts, the read models, the logger |
| Domain events | `carts`, `checkouts`, `orders`, `products`, `attributes`, `stock`, `reservations` | The aggregate's ID | Each aggregate's events | `/events`, the logger, except `attributes` and `reservations`, which only the logger reads |
| Webhooks | `payment-webhooks` | The payment, authorization or capture the call was about | `PaymentEvent` | Sales, which finishes a sale from its capture, `/events`, the logger |
| Dead letters | `dead-letters` | The dead letter's ID | `DeadLetterEvent`: each record a subscription gave up on, and what a person did about it | The admin page, the logger |
| Operations | `operations` | The service's name | `OperationRecord`, written only | The logger |

The topics are the store of record. Products, carts, checkouts, orders, refunds, each product's stock, reservations and finished restocks are saved as their events in their topics, through an `EventSourcedRepository`. Each repository keeps a copy of its topic in a `Store`, built from the topic. The fake payment processor keeps its records the same way. Each call it answers sends exactly one webhook, which is how the call is saved, and its authorizations, captures, refunds and answers are built from those.

Using a broker as an event store has two well-known problems. The first is that a topic can't refuse a write that conflicts. So the version check happens against the store instead, holding the aggregate's lock until the store has the event. That's only safe with one writer for each aggregate. With several nodes, only the node that owns an aggregate's partition saves it, and a node that has lost one is fenced off, as [Running as a cluster](cluster.md) explains.

The second problem is that loading one aggregate would mean reading a whole partition. So nothing is ever loaded from the topic one aggregate at a time. The store keeps every aggregate, and the projection carries it on from where it got to in the topic. Only a store that starts empty reads the whole topic.

A save only changes the copy once the topic has the event. If the topic doesn't confirm it, or the caller stops waiting, the event may or may not be there, so the projection runs again before that aggregate is used again. There's no outbox between a save and its topic, so there's no gap in which a saved event could be lost before it's sent.

A handler's read catches up with the topic first. Here's why that matters. A save writes its event to its topic, and only then to its copy, and a translator reads the topic too. So another context can hear about a change before the copy shows it. If that context's handler then read the copy, it would find the state from before the change, such as a return that isn't restocked yet when its refund comes back. So a `Subscription` runs its handler under `CaughtUpReads`, and every read the handler makes runs the projection up to the end of the topic first, which the save that caused the event has already reached. Reads waiting at the same time share a run. [#31 in the plan](../PLAN.md#31-every-save-and-every-handlers-read-reads-its-topic) covers what that costs.

Every other read takes the store as it is. A shopper still sees what they saved, since a save returns only once the store has its event. What they can miss is a change saved a moment ago by someone else, which is the same lag a view already has. It used to be otherwise, and the difference is large: in a load test of three nodes on one laptop on 2026-11-14, with about 40 shoppers arriving a second, reads that caught up first left a request taking 23 seconds at the median, and not one shopper paid. Reading the store as it is brought the median down to 2 seconds, and over 900 paid. A read that waits for the projection waits for the run before it as well, and on a cluster it's a request to another node, so reads were queueing behind each other and holding up the saves that needed the projection. The first read of a repository on a node does run the projection, once, so that a node starting on a store that's behind its topic brings it up to date.

Every reader is either a group or a follower. Subscriptions and the logger are consumer groups, so each keeps its place and sees every record at least once. The event log in the UI follows each topic from its newest records with `EventLog.follow`, belonging to no group, because a live view only needs what's happening now.

## Who reacts to what

| Subscription | Reads from | Does |
|---|---|---|
| `sales-from-checkouts`, `sales-from-orders` | Checkouts, orders | Publish to sales what each saved event tells the other contexts, such as `CheckoutPaid` for `CheckoutCompleted`. See [Translating a change for other contexts](#translating-a-change-for-other-contexts). |
| `inventory-from-sales` | Sales | Takes a return's items back on `ReturnAccepted`, and sells a paid checkout's stock on `CheckoutPaid` |
| `payments-from-sales` | Sales | Refunds on `RefundRequested`, and publishes `RefundSucceeded` or `RefundRejected` |
| `sales-from-inventory` | Inventory | Records that a return is restocked on `StockRestocked`, which `sales-from-orders` turns into `RefundRequested` |
| `sales-from-payments` | Payments | Records a return as refunded, or its refund as failed |
| `sales-from-payment-webhooks` | The processor's webhooks | Finishes a sale on `PaymentCaptured` if the request that paid didn't, such as when the server stopped. See [Completing](checkout.md#completing). |
| `product-sales` | Sales | Keeps the [sales read model](events.md#sales-a-read-model-that-can-be-rebuilt), and the revenue total it adds up to, up to date from `SaleRecorded` and `RefundIssued` |

The handlers are ordinary service methods, such as `InventoryService.handle` and `ReturnService.handle`, that return a `Result`, so the services stay pure. Most read another context's integration events. `sales-from-payment-webhooks` is the odd one out. It reads the processor's webhooks, the way a real shop's webhook endpoint hears from the vendor, which is why a `Subscription` takes any kind of event. The subscriptions that call the handlers are in infrastructure, and `Dependencies` wires them up.

## Translating a change for other contexts

A checkout or an order saved through the store is saved to its own topic and nowhere else. Afterwards, an `IntegrationEventTranslator` publishes what the change tells the other contexts, so no save ever writes to two topics. A running node saves them as commands on Kafka Streams instead, which publish as they save, as [Saves as commands](#saves-as-commands-on-kafka-streams) explains, so its translators don't run. Tests that save through the store still use them. `sales-from-checkouts` reads the `checkouts` topic and `sales-from-orders` reads `orders`, and each one publishes to `sales` whatever `integrationEventFor` gives it.

If you've used the outbox pattern, the domain topic does the same job here. It's the record of truth, so an event that was saved gets translated sooner or later.

An event has to carry everything its integration event needs. `CheckoutEvent.integrationEventFor` and `OrderEvent.integrationEventFor` work from the event alone, since the aggregate may have moved on by the time the event is read. So `CheckoutCompleted` carries its `reservationId`, for `CheckoutPaid`, and `ReturnRestocked` carries its `captureId` and amount, for `RefundRequested`.

Only the stream's owner publishes. A translator publishes through the sales topic's `AggregateLog`, fenced the same way a save is, and `SourceRulesTest` allows it to use one along with the repositories.

A second copy is skipped by whoever reads it. If a translator stops after publishing but before acknowledging its event, it publishes the integration event again. The group acknowledges each event before handling the next, and only the partition's owner publishes, so the second copy comes straight after the first among what that translator publishes to the stream. `inventory-from-sales` and `payments-from-sales` already allow for a repeat. `product-sales` remembers the last sale or refund it counted in each partition, and skips the same one if it comes straight after. That's one value per partition, so it doesn't have to remember anything per order. That's why the Kafka log commits after every record, at the cost of a round trip each. If acknowledgements were batched, a crash could repeat a whole run of integration events, and `product-sales` would need to remember more.

A translation that keeps failing becomes a dead letter like any other, and its integration event waits until it's replayed ([#17 in the plan](../PLAN.md#17-a-long-outage-makes-dead-letters)).

Integration events arrive one hop after their change, and `CheckoutPaid` and `SaleRecorded` come from two different topics, so they can arrive in either order. Nothing relies on their order *(inferred)*.

## Seeing it lag

Choreography is eventually consistent, and it's much easier to believe that when you can watch it happen. The admin page's Subscriptions view shows, for each subscription, how far it has got in each partition, its backlog, how many of its events became dead letters, and its latest error. It refreshes every second. Start a return, or pay for a checkout, and you'll see the counts move and then settle.

## Dead letters

A record that a subscription fails to handle 10 times is set aside, so the records behind it can go on. It's never replayed automatically. Something failed ten times in a row, so a person should look at why first. The Subscriptions view lists every dead letter that's waiting, oldest first, with its subscription, the event's type, where the record is, and why it failed.

A dead letter is an aggregate. `DeadLetter`, in `domain.operations.deadletter`, is saved on the dead-letters topic like any other aggregate, so it survives a restart and every decision about it is kept. It goes from waiting to replayed or dismissed. A replay that fails is recorded too, and leaves it waiting with the new reason. Operations sits outside the four contexts, since it's about running the application and not about the business.

It holds where the record is, not a copy of it. The source topics keep every record, so a replay reads the record fresh with `EventLog.read` and decodes it with whatever code is running at the time. That's what makes it possible to replay a record that couldn't be read before, such as one written with a schema this version doesn't know, once a version that does know it is deployed.

A replay goes through the subscription's own handler. `DeadLetterService.replay` hands the record to the subscription that gave up on it, once, through the `DeadLetterReplayer` port, which `Messaging` implements. It isn't published again, because then every other group would get it a second time. Each handler already checks the current state, because any event can arrive twice. So a record that no longer fits is refused, and the admin sees why:

| Subscription | What a late replay does |
|---|---|
| `sales-from-checkouts`, `sales-from-orders` | The integration event is published again, which every reader allows for |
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

Everything survives a restart. Every repository's copy in Redis, and the sales figures, carry on from where they got to in their topics. Each subscription carries on from its group's committed position and handles a few events twice, which the idempotent handlers make harmless.

A position can be kept and read from. `publish` says where a record went. A `LogPosition` can be written as text and read back by its own log with `positionOf`, and `readAll(after)` reads only what came after a set of positions, one for each stream, such as a partition. That's what lets a store remember how far through a topic its copy has got, and catch up from there.

## How a repository keeps its copy

`EventSourcedRepository` keeps its copy of the topic in a `Store`, such as Redis, so it doesn't have to fit in memory and it survives a restart.

Only the projection writes to the store. It reads the topic in order with `readAll(after)`, from wherever the store says it got to, and hands each event to the repository's `apply`, which adds its changes to a `StoreBatch`. A batch reads through its own changes, so five events on one cart become a single write of that cart.

Applying an event usually reads something first, such as the cart's previous event, which it moves in the index of carts by when they last changed. Read one at a time, those reads were most of a run: in a load test a carts run of 174 events spent 630 milliseconds applying them, about 3.5 a read. So before a batch is applied, the repository's `readAhead` names what its events will read, and the batch reads all of it from the store in one request. Only the projection writes to the store, so nothing read ahead can change before the batch is written.

A batch is written in one go, along with the positions it reached. So the store never holds half a batch, its positions only ever move forward, and a crash between batches costs nothing, since the next run simply starts from the last batch written. A batch is written when nothing more is ready, or once it has `FLUSH_EVERY` (100) events. That second case is where catching up after a restart gets its speed.

A save waits for the projection to write its event. The save holds its lock the whole time, so the next read sees the change and the version check stays correct. Saves waiting at the same time share one run, and a save is done once the projection's position in its stream `reaches` its event. A broker can confirm a record a moment before a reader can see it, so a run can stop just short of the event. When that happens, it runs again until it gets there.

An aggregate that can't be trusted waits for the projection. If recording or writing fails, the topic may have the event while the store doesn't, so the projection runs again before that aggregate is next used. A write whose answer was lost may or may not have reached the store, so the projection reads the store's positions again instead of trusting its own.

Locks are a fixed set, chosen by each key's hash, so they don't grow with the number of aggregates. Two keys can share a lock, which only means one waits for the other, so nothing may ever hold two locks from the same set. A rule that spans aggregates, such as a unique SKU or one open reservation per holder, takes a lock from a second set while it checks the store and saves.

Nothing that grows is kept in memory. Each aggregate, each event and each lookup, such as the order a return belongs to, is a value under its own key. Lists, such as orders newest first, are indexes, whose members `IndexMembers` writes so they sort by time.

On Kafka, one reader is kept for each topic. Making a new consumer for every run took several seconds over a checkout's saves, so `KafkaEventLog` keeps one for `readAll`, and a read that finds it busy makes its own.

On Redis, writes don't wait for each other. A write is a transaction, which holds its connection until it's done, so with one connection for writing, every repository's projection would wait for every other's. In a load test that held the whole server to about 200 writes a second. So `RedisStore` keeps eight connections for writing, and a write takes whichever is free. Writes that must keep their order still do, since each projection's runs take turns and a save waits for its write to be made.

A write waits for Redis twice, not four times. A fenced write watches its streams' epochs, reads them to check them, begins a transaction, and ends it with its changes. Redis answers a connection's commands in the order they came, so the watch goes with the check, and the transaction's start goes with its changes and its end. Each wait for an answer was also a wait for a thread, on a machine whose CPU was full. In two alternating rounds of heavy runs on three nodes on 2026-11-15, waiting twice took a batch's write from about 6ms to about 2.5ms at the median, a run from about 10ms to 6ms, and completing a checkout from about 190ms to 134ms, with the subscriptions' largest backlog about 500 events where it had been 770 to 1,530. On one server at 8 shoppers a second, where nothing waits for a thread, it saved about half a millisecond a write.

## Saves as commands, on Kafka Streams

Everything above is the application doing by hand what Kafka Streams does for a living: keeping a copy of a topic, remembering how far it got, taking turns on a lock, and fencing off a node that lost its partitions. So the aggregates are moving onto Streams, one kind at a time, which is [#74 in the plan](../PLAN.md#74-everything-on-kafka-streams). Everything a running node saves has moved, down to the fake payment processor's calls. The store-backed repositories this document describes are still there for the tests, until the store goes.

A save is still the event the service proposes, and the repository still answers with the same errors. What changes is who checks it. `StreamsAttributeRepository` sends the event as a command to the `attributes-commands` topic, keyed by the attribute's ID, and waits. In `AggregatesTopology`, the task that owns that partition checks it against the attribute in its store: a creation for an attribute that exists is `AttributeAlreadyExists`, a change to one that doesn't is `AttributeNotFound`, and a change that doesn't follow on from its version is `AttributeVersionConflict`, just as `EventSourcedAttributeRepository` checks. A task handles its partition's commands one at a time, so that's all the locking a save needs.

An accepted command is written to the `attributes` topic, which is still the record of truth, with the attribute after it to `attributes-state` and a reply to the `replies` topic. Streams commits those, the task's store and its place among the commands in one transaction. So a save is never half made, and a node that has lost the partition can't save to it, because Streams fences off its transaction. That's what claims, epochs and claim markers do for the other aggregates.

Every node reads `attributes-state` into a global table, so any node answers a read, or a page of the list, from its own copy. The list is a set of keys in that table, written so they sort oldest first, as an index in the store did. Every node also reads the replies, and hands each to whichever of its saves is waiting for it. A save then waits until its own node's copy shows the change, so a read straight after it sees it, as it did with the store. A save that conflicts waits too, until its node's copy shows the version it conflicted with. A checkout that two finishers complete at once is why: the one that loses reads the checkout to see that the other completed it, and it mustn't find it still being paid for.

Products show what else an aggregate can ask of its task. A SKU must be unique, which no one product could check. But `newId` makes each product's ID go to its SKU's partition, so the one task that handles that partition's commands sees every product with that SKU, and keeps the SKUs it has given out in its store. A second product with a SKU that's taken is refused with `DuplicateSku`, even when two nodes try at once, with no second set of locks. And since every cart read shows each product as it was when it was added, a product keeps its history: every event and every version goes to `products-state` too, so `findVersion` and the admin's history read them from the node's own copy.

Carts show two more. An expired cart is removed rather than changed, so `CartSpec` says which event removes it, and its task takes the cart, its place in the list and its events out of the state topic, keeping only that its ID was used, so a new cart can't take it. And carts are where a bug would hurt most, so an event the aggregate refuses, which only a bug could propose, is replied to as refused, and the save fails with that bug. It isn't thrown inside the topology, since that would stop every aggregate's saves with it.

Checkouts and orders show the last thing a command can do: tell other contexts in the same breath. Each spec has a `Publication`, which gives the integration event for an event with the same `integrationEventFor` a translator uses, and the task writes it to `sales` in the transaction that saves the event. So a sale or a payment is published exactly once, no translator reads `checkouts` or `orders` to publish it afterwards, and nothing is published for an event that wasn't saved. Readers already read only what a committed transaction wrote. Each transaction also leaves a commit marker in every partition it wrote to, which takes an offset but is never read, so a consumer passes over the offsets it never received when a record after them is acknowledged, as it passes over records fenced off. A checkout's version check is still what lets only one request begin paying for it: two requests that both try are two commands at the same version, and the task accepts the first.

Stock and reservations show the last two. Many checkouts change one product's stock at once, and none of them should fail just because another got there first, so stock doesn't take events at a version. `StockSpec.commands` is a `CommandSpec`: a save sends the `StockChange` itself, and the task runs it on the product's stock as its store holds it, with `Handle` in place of `Decide`. A product's changes take turns in its task, so each hold is checked against the stock the one before it left, and a refusal such as `InsufficientStock` comes back in the reply as the domain's own error. A reservation is saved as an event, but its holder may have only one open at a time, which no one reservation could check. So `newId` puts a holder's reservations in one partition, as a product's ID goes with its SKU, and the task keeps a note of each holder's latest reservation in its store. `refusalOf` reads the note and refuses a new reservation with `ActiveReservationExists` while the last one is open. A restock that a product took back is a note in its task in the same way, so the same restock can't come back twice. A finished restock is only ever created, so a second one is refused as one that exists.

Refunds and dead letters need nothing new, apart from one count. The Subscriptions view shows how many dead letters are waiting from each subscription, and shouldn't read them all to say so. A subscription's dead letters share a partition, since `newId` makes their IDs to, so the task keeps the count, as `countsOf` tells it to, and writes each change of it to the state topic, where every node reads it.

The fake payment processor isn't an aggregate, so it has a part of the topology to itself. Its rules, in `FakeProcessorRules` in `commerce-fakepayments`, decide each call from what's recorded about its payment, which they read through `PaymentRecords`. `StreamsPaymentProcessor` sends each call to its payment's partition, and the task that owns it runs the rules on the records in its store, sends the webhook to `payment-webhooks`, and answers, all in one transaction. A call repeated with the same idempotency key gets the first one's answer, as a vendor's would. The processor on the store follows the same rules, reading its records from the store instead, so the rules are written once.

A node's tasks move when it stops. `StreamsAggregates` leaves the group as it closes, which Streams doesn't do by default, so another node takes its tasks over at once, and a node that dies loses them after 10 seconds, as it loses its partitions.

The cost is the wait. A save goes through a topic, a task and a transaction before it's answered, so the topology commits every 10 milliseconds, where Streams would otherwise wait 100. `StreamsAggregates` runs it all on each node, starting before the node seeds, since seeding saves attributes, and `StreamsAttributeRepositoryTest` holds it to what the repository promised.

## On Kafka

The messaging is shaped so that a broker plugs in without changing the domain, the services or the handlers. `commerce-kafka` does that for Kafka. `KafkaTopics` opens a `KafkaEventLog` for each topic, and `main` hands them to `Dependencies`, along with a `RedisStore`, with a codec for each kind of value from `StoreCodecs`, and an `OpenSearchIndex` that the product search keeps products in, since nodes share it. `main` finds the three from `KAFKA_BOOTSTRAP_SERVERS`, `REDIS_URL` and `OPENSEARCH_URL`, and refuses to start without them. Redis also keeps the claims on partitions, and a reset clears it along with the topics.

The table compares what the port asks for with how Kafka gives it, and with what Pulsar would use if someone built it:

| The port | On Kafka, as built | On Pulsar, if it were built |
|---|---|---|
| `AggregateLog.record` with nothing else to publish | `publish` returns once the broker has the record, from an idempotent producer that waits at most 1ms to batch, and then for every replica | A producer, sending and waiting |
| `EventLog`, split into streams by `streamOf` | A topic with 12 partitions, keyed by `TopicSpec.key`, and named with a prefix, such as `commerce.sales`. The log picks each record's partition with the same hash as Kafka's default partitioner, so `streamOf` and where a record lands can't disagree. | A partitioned topic, or Key_Shared subscriptions |
| What the operations topic keeps | `retention.ms` of 7 days. Every other topic keeps its records for good, since the topics are the application's store, and the setting is applied again to a topic that's kept from an earlier run | A retention policy |
| `AggregateLog.record`, written with the node's claim on the stream | The shared idempotent producer, with the epoch in a header, and the claim checked in Redis afterwards | A producer, with the epoch as a message property |
| `EventLog.claim` and `StreamEpoch` | A claim marker is a record with no value and a header of its own. A group commits the epoch in force at its place as the offset's metadata. | The same, in a message property and a cursor's properties |
| `follow` for a live view | A consumer with no group, assigned every partition and seeking near the end | A non-durable reader |
| `TopicServiceLog` | The same, through the shared producer. A report the broker refuses goes to logback | A producer, sending without waiting |
| `PartitionOffset` | The same: a partition and offset | A `MessageId` |
| A consumer group's committed offsets | `commitSync` as each record is acknowledged | Acknowledgements, kept by the broker |
| `retryLater` and backoff | The consumer pauses the partition, and seeks back to the record once it's due | Negative acknowledgement with a redelivery backoff |
| A dead letter after 10 attempts | The group commits past it, leaving the record in its topic, and the subscription records a `DeadLetter` with its position | A dead-letter policy |
| `read` for a replay | A consumer in no group, assigned the record's partition and seeking to its offset | Reading a message by its `MessageId` |
| `readAll` for a rebuild | A consumer with no group, reading every partition from the start, a poll at a time, up to the end offsets it found first | A reader from `MessageId.earliest` up to the last message ID it found first |
| `progress` and the backlog | The group's place against each partition's end | Subscription backlog |

The topics are kept between starts, since they're where everything is saved. The broker keeps its data in a volume, which outlives `docker compose down`. `./reset.sh` deletes every topic and group under the prefix, every key in Redis and the search's index, for a fresh start, and the next start makes the seed data again. The index has to go too. A rebuild only writes products, so an index kept across a reset would still find the products from before it, and the services would leave them out of the list, which would show pages with gaps. A server never resets on its own, since with several nodes one would delete the topics from under the others.

A consumer reads its node's partitions itself. Each group's consumer is assigned the partitions its node owns, instead of joining the group, since the nodes already share the partitions out through the ownership group, and joining would mean waiting on a rebalance of its own. [Running as a cluster](cluster.md#background-work) explains the ownership group. Kafka's consumer moves past whatever it returns, so before each poll it seeks back to the group's place. That way a record that wasn't acknowledged comes round again, as the contract requires.

What's never delivered counts as handled. A claim marker, and a record a claim fenced off, take up an offset but are never delivered. When a poll finds only those past the group's place, the consumer commits past them, with the epoch in force there.

A save writes one aggregate's change, and nothing else. An aggregate is the only boundary the application keeps consistent all at once. `AggregateLog.record(event)` writes one aggregate's event to its topic, and what other contexts hear of it is published afterwards by a translator. There are no log transactions. A node that has lost a partition is fenced by its claim, as [Running as a cluster](cluster.md#fencing-a-node-that-doesnt-know-it-lost-its-partitions) explains, and `SourceRulesTest` keeps `AggregateLog` to repositories and the translator. A change that spans aggregates, such as buying a cart, stays a process of separate saves.

A few choices keep the messaging broker-neutral:

- Positions are opaque. A `LogPosition` is only ever passed back to the log that made it, because a Kafka offset is a number in a partition, while a Pulsar `MessageId` isn't a number at all.
- The consumer reports outcomes and doesn't move a checkpoint itself. Kafka and Pulsar retry in different ways, so `Subscription` only says whether a record was handled, and the log carries that out.
- Logs carry events, not bytes. Encoding belongs to the log, so a broker's log can use its own format, such as Avro, and nothing outside it sees the bytes. A record the log can't read still arrives, as an `EventDecodeFailed`, so it's retried and set aside as a dead letter instead of being lost. See [Integration events on the wire](events.md#integration-events-on-the-wire).
- There's one contract for every log. `EventLogContract`, in `commerce-messaging`'s test fixtures, says what a log must do, partition by partition, so another broker's log would be held to the same rules as Kafka's.
- Status is a backlog. Both brokers report how far behind a consumer is, but neither has one global position to compare against, so the panel shows a backlog and each partition's progress.

What would still need work *(inferred)* is a schema registry with a compatibility rule, once the contexts are deployed separately and can no longer change together.
