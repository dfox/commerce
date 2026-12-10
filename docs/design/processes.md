# Processes across contexts

[← README](../../README.md)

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
| The log as the store | An event is saved by writing it to its topic, so there's no separate store for it to be copied from, and nothing to lose in between. An integration event is published in the same transaction as the change that causes it | The repositories, whose save writes one aggregate's event to its own topic, and a `Publication`, which writes what it tells other contexts alongside |
| A partitioned log | Holds a context's events for anyone to read. Events with the same key keep their order. | `EventLog`, split into streams by key, which [Kafka](../infrastructure/kafka.md#partitions) keeps as partitions |
| Consumer groups | Each subscriber reads at its own pace, and the log remembers how far each has got | `EventConsumer`, one group per `Subscription` |
| Idempotent handlers | An event is marked handled only after it's handled, so it can arrive twice, and handling it twice must be harmless | Each handler checks whether its work has already happened |

Infrastructure owns the plumbing. Everything here is in `infrastructure.messaging`, and all the domain knows about is `IntegrationEvent` and its `key`. The services only see four ports: `SubscriptionMonitor`, which reports `MessagingStatus`; `ServiceLog`, which they report to; `DomainEventFeed`, which `/events` reads; and `DeadLetterReplayer`, which hands a dead letter's record to its subscription again.

Each event has a key, such as its order's ID, and the log keeps events with the same key in order. So a return's `ReturnAccepted` and `RefundIssued` stay in order, while events about different orders can be handled side by side. A failure only holds up its own partition.

A consumer says what happened, and the log decides what to do about it. `Subscription` polls, decodes and handles each record, then calls `acknowledge` or `retryLater`. The retry policy belongs to the log. A record is tried again 200ms later, then 400ms, and so on, doubling up to 30 seconds. After 10 failures in a row, which is about 80 seconds, the log sets it aside as a dead letter so the records behind it can go on. The subscription reports `EventDeadLettered` to the operations topic and records a `DeadLetter` for a person to look at, as [Dead letters](#dead-letters) describes. A record that can't be decoded fails the same way.

A subscription handles its partitions at the same time. A poll brings each partition's records as a list of their own, and each list is handled in order, so a failure still stops only the records behind it in its own partition. Most of a handler's time is spent waiting for its saves, so handling one partition after another would mean waiting for one save at a time. Under heavy load, a subscription that did that fell further and further behind, and a paid checkout's stock stayed held for minutes before it was sold. Handled together, it keeps up, and the stock is sold within seconds. The handlers allow for it, since each saves through repositories that check every change against its aggregate's version.

A handler that throws is a bug, so it's reported as `SubscriptionHandlerFailed`, and its record is tried again like any other. If polling or acknowledging throws instead, because the broker restarted for example, the run is reported as `SubscriptionRunFailed` and the subscription carries on after a pause, reading again whatever it hadn't acknowledged.

Waking up is only a hint. A subscription asks its consumer to wait for a record to arrive or come due again, as Kafka's `poll` does, and also polls every second anyway. So a missed signal costs a second at most, never an event.

## Topics

Integration events aren't the only thing on the broker. Everything the application does goes to a topic of one of five kinds: integration events between contexts, each aggregate's domain events, the payment processor's webhooks, dead letters, and operations, which only people read. They share the same machinery but play different parts. [Every change goes to a topic](events.md#every-change-goes-to-a-topic) lists each topic, with its key, what writes it and what reads it.

The topics are the store of record. Every aggregate is saved as its events in its topic. The fake payment processor keeps its records the same way: each call it answers sends exactly one webhook, which is how the call is saved.

Using a log as an event store has two well-known problems. The first is that a topic can't refuse a write that conflicts. So a save doesn't write to the topic itself. Each aggregate has a single writer, which takes its changes one at a time and checks each against the aggregate before writing it. The second is that loading one aggregate would mean reading a whole stream. So nothing is ever loaded from its events. The writer keeps each aggregate as it is, and every node keeps a copy of it. [Kafka Streams](../infrastructure/kafka-streams.md) explains how a save works.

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

There's no gap here. Each aggregate that tells other contexts something has a `Publication`, which gives the integration event for an event, with `CheckoutEvent.integrationEventFor` or `OrderEvent.integrationEventFor`. The save writes it to `sales` in the same transaction as the event and the aggregate's state, as [Kafka Streams](../infrastructure/kafka-streams.md#what-each-aggregate-asks-of-its-task) explains. Readers read only what a committed transaction wrote, so an integration event is published exactly once, and only for an event that was saved. If you've used the outbox pattern, the transaction does the outbox's job.

An event has to carry everything its integration event needs, since the integration event is made from the event alone. So `CheckoutCompleted` carries its `reservationId`, for `CheckoutPaid`, and `ReturnRestocked` carries its `captureId` and amount, for `RefundRequested`.

Inventory and payments publish the same way, since a finished restock and a refund's outcome are only ever saved to their context's own integration topic. Saving one is publishing it.

`CheckoutPaid` and `SaleRecorded` come from different aggregates, so they can arrive in either order. Nothing relies on their order *(inferred)*.

## Seeing it lag

Choreography is eventually consistent, and it's much easier to believe that when you can watch it happen. Start the shop with `--telemetry`, and Grafana's dashboard shows each subscription's lag, the most records it has still to handle in any one partition, beside the sales report's and the aggregates'. Start a return, or pay for a checkout, and you'll see them rise and then settle. [Telemetry](../operating/telemetry.md) explains where the figures come from. The admin page's Dead letters view shows what each subscription gave up on.

## Following a request

Say a shopper writes in to say they paid and their order never showed up. Each aggregate's events share its ID, so we can follow their checkout through the `checkouts` topic. But paying for a checkout does far more than change the checkout. Sales tells inventory, inventory sells the stock, the processor sends its webhooks, and anything refused along the way goes to the operations topic, which no aggregate's ID ties to. What we want is everything one request caused, wherever it ended up.

So every request is handled with a `CorrelationId`, and every record it leads to carries it, in the `commerce.correlation-id` header. We call it a correlation ID rather than a request ID because not all work starts with a request. A periodic job's run, or a subscription handling a record that has no ID, gets one of its own, and it ties together what that work did in the same way. It's not a field in the events. An event says what changed, and many have no request behind them at all, such as those a periodic job makes. The ID rides in the coroutine context instead, as a [`CorrelationId`](../../commerce-messaging/src/main/kotlin/io/dfox/commerce/infrastructure/messaging/CorrelationId.kt), so the domain and the services never see it, and infrastructure picks it up wherever it writes. A request gets its ID from [`correlateRequests`](../../commerce-app/src/main/kotlin/io/dfox/commerce/CorrelationIds.kt), which sends it back in `X-Correlation-ID`. [`StreamsAggregates`](../../commerce-kafka/src/main/kotlin/io/dfox/commerce/infrastructure/messaging/kafka/StreamsAggregates.kt) sends it with each command, [`AggregatesTopology`](../../commerce-kafka/src/main/kotlin/io/dfox/commerce/infrastructure/messaging/kafka/AggregatesTopology.kt) copies it onto everything the command writes, and [`EventLog.publish`](../../commerce-messaging/src/main/kotlin/io/dfox/commerce/infrastructure/messaging/EventLog.kt) writes it beside anything else that's published, such as a service's error. A [`Subscription`](../../commerce-messaging/src/main/kotlin/io/dfox/commerce/infrastructure/messaging/Subscription.kt) handles each record with the record's ID, a [`PeriodicJob`](../../commerce-infrastructure/src/main/kotlin/io/dfox/commerce/infrastructure/PeriodicJob.kt) gives each run one of its own, which its failure is reported with too, and [`EventLogger`](../../commerce-app/src/main/kotlin/io/dfox/commerce/EventLogger.kt) puts it in each line it logs. Each says how in its KDoc.

The subscriptions are what make it reach across contexts. When the shopper pays, `CheckoutPaid` goes to `sales` with their request's correlation ID, and `inventory-from-sales` handles it with that ID, so the `StockCommitted` it saves carries it as well. A replayed dead letter is handled with its record's ID too, so its outcome joins the request that first caused it, not the admin's replay.

The client can choose the ID, as long as it's a UUID, since the case where it's most needed is the request that never got an answer, like a shopper who clicks "Pay" and loses their connection. A client that makes the ID before it sends knows it either way. Anything else in the header is replaced, so every ID in the topics is one we can read back.

## Finding what a request did

Following a request is only useful if we can find what it did. A topic can't be searched by a header, so the shopper who quotes an ID would otherwise send us searching the logs. So every record also goes into an index of its own, found by the work it was written for. [`IndexedRecords`](../../commerce-infrastructure/src/main/kotlin/io/dfox/commerce/infrastructure/backoffice/IndexedRecords.kt) reads every topic as the consumer group `records`, the way the logger does, so the nodes share the work, and writes each record as the logger writes it, under its topic and its place there, so writing one again changes nothing. A record that can't be read goes in too, as what went wrong reading it. So does one whose message can't be written, such as an event with a property that can't be turned into JSON, which is also reported. Otherwise its batch would fail every time, and nothing after it in its topic would ever go in. A record the index refuses would do the same, so when a batch fails, its records are written one at a time, and one that's refused goes in as why it was refused, and is reported. If even that fails, it's the index that's failing rather than the record, so the batch comes again later.

The admin's [records page](frontend.md#records) asks it two questions. A correlation ID gives everything one request or run led to, across every context, oldest first, so it reads as the story of what happened: the cart that changed, the stock that was committed later, and any error along the way. An actor, such as `shopper:<id>`, gives everything done for them, across every request and visit, newest first. Each record's time is the one its writer gave it, and every event a command saves has that command's time, so several often share a millisecond. Those are listed by their place in their topic, which keeps a cart's 99th event before its 100th. That's closer to a shopper's whole visit than one request's ID, which only covers one click.

The index holds what the topics hold. If it's new, such as after OpenSearch lost it, it's built again from everything the topics still have, beside the group, since the group would only carry on from where it got to. Every node would write the same records, so only the node that sweeps builds it, and it checks once a minute, since the index can be lost while the nodes run, not only before they start. A build that fails is tried again a second later, then twice as long each time, up to the minute, since each try reads every topic from the start. Errors age out with the operations topic's 7 days when it's built again, while domain events stay for good. After writing a batch that wasn't full, the indexer waits a second before it reads again, since under load a read finds only a few records, and writing them a few at a time took so much of the nodes' and the index's time that every request in the shop got slower. A batch takes up to 500 records from each of a topic's partitions, and one that filled any of them means more is waiting, so it reads again straight away, and a backlog, such as a whole topic after the group starts again, is caught up at the rate the index can take rather than a batch a second. So the index can be a second or two behind the topics, which doesn't matter for looking into what happened. [OpenSearch](../infrastructure/opensearch.md#the-index-of-records) says how it's kept.

Failures that happen outside our own code, such as Ktor's own errors, still aren't on any topic, and so aren't in the index either, which the plan's [#28](../../PLAN.md) records.

## Who acted

The correlation ID ties together what one piece of work did, but it doesn't say whose work it was. Say an admin opens a cart's history and sees an item removed. Did the shopper take it out, or did a process do it? And when inventory commits stock because a checkout was paid for, the `StockCommitted` it saves should say which shopper paid, though no shopper's request wrote it.

So every record also says who acted, in the `commerce.actor` header. It names who started the work, not whatever happened to write the record: a shopper, as `shopper:<id>`, an admin, as `admin:<id>`, someone with no session, as `visitor`, or a process that nobody asked for, as `process:<name>`. It travels as the correlation ID does. An [`Actor`](../../commerce-core/src/main/kotlin/io/dfox/commerce/service/Actor.kt) rides in the coroutine context, the logs write it beside each record, and a [`Subscription`](../../commerce-messaging/src/main/kotlin/io/dfox/commerce/infrastructure/messaging/Subscription.kt) handles each record as the actor it carries, so the shopper who paid is the actor on the `StockCommitted` that inventory saves later. A replayed dead letter keeps its record's actor too, rather than becoming the admin's who replayed it.

The actor alone would hide something, though. That `StockCommitted` says the shopper acted, but the shopper didn't write it. So a second header, `commerce.via`, names the subscription or job that wrote a record, if one did, such as `inventory-from-sales`, held in the context as a [`Via`](../../commerce-messaging/src/main/kotlin/io/dfox/commerce/infrastructure/messaging/Via.kt). A cart's history can then tell the shopper's own changes, which have no via, from those a process made for them. We could have kept only the immediate actor, the subscription, and found the shopper by following the correlation ID back to the request, but that's a search through every topic for something a header can just say.

The actor is set where it's known. The HTTP layer sets it from the request, as [Identity and sessions](identity.md#who-acted) explains. A [`PeriodicJob`](../../commerce-infrastructure/src/main/kotlin/io/dfox/commerce/infrastructure/PeriodicJob.kt) is its own origin, so a run of `cart-expiry` is `process:cart-expiry`, through `cart-expiry`, and so is seeding when a node starts. A subscription handling a record that names no actor acts as itself. The correlation ID can't stand in for the actor, since a client may choose its own ID, while the actor comes from a session our server sealed.

Who acted describes the work, not the change, so it's a header rather than a field in the events, like the correlation ID. Where the business cares who did something, such as who approved a refund, that would be a field on the event instead, since then it's part of what changed. Topics are kept for good, so the actor is only ever an ID that means nothing on its own, never a name or an email.

The logger writes both beside each record, and the admin sees them beside each event in the event log and the entity log, as [Frontend](frontend.md#event-log) describes. Each actor there links to everything done for them, as [Finding what a request did](#finding-what-a-request-did) explains. The entity log reads them through [`EntityEvents`](../../commerce-core/src/main/kotlin/io/dfox/commerce/service/backoffice/EntityEvents.kt), and `/events` through `DomainEventFeed`, which give each event as a [`Recorded`](../../commerce-core/src/main/kotlin/io/dfox/commerce/service/Recorded.kt), the event with who it was for. The [Kafka document](../infrastructure/kafka.md) says how the headers are written.

## Dead letters

A record that a subscription fails to handle 10 times is set aside, so the records behind it can go on. It's never replayed automatically. Something failed ten times in a row, so a person should look at why first. The admin page's Dead letters view lists every dead letter that's waiting, oldest first, with its subscription, the event's type, where the record is, and why it failed.

A dead letter is an aggregate. `DeadLetter`, in `domain.operations.deadletter`, is saved on the dead-letters topic like any other aggregate, so it survives a restart and every decision about it is kept. It goes from waiting to replayed or dismissed. A replay that fails is recorded too, and leaves it waiting with the new reason. Operations sits outside the four contexts, since it's about running the application and not about the business.

It holds where the record is, not a copy of it. The source topics keep every record, so a replay reads the record fresh with `EventLog.read` and decodes it with whatever code is running at the time. That's what makes it possible to replay a record that couldn't be read before, such as one written with a schema this version doesn't know, once a version that does know it is deployed.

A replay goes through the subscription's own handler. `DeadLetterService.replay` hands the record to the subscription that gave up on it, once, through the `DeadLetterReplayer` port, which `Messaging` implements. It isn't published again, because then every other group would get it a second time. Each handler already checks the current state, because any event can arrive twice. So a record that no longer fits is left alone or refused, and the admin sees why. [`InventoryService`](../../commerce-core/src/main/kotlin/io/dfox/commerce/service/inventory/InventoryService.kt) restocks a return once, by its restock's ID, and commits a paid checkout's reservation, which is pinned so it's still there. [`RefundService`](../../commerce-core/src/main/kotlin/io/dfox/commerce/service/payments/RefundService.kt) leaves a return that already has a refund alone, and the processor's idempotency key keeps it from paying twice. [`ReturnService`](../../commerce-core/src/main/kotlin/io/dfox/commerce/service/sales/order/ReturnService.kt) leaves a return that has passed the event's step alone, and refuses the event for one that hasn't reached it yet, so it's tried again rather than dropped. Each handler's KDoc says what a second or late arrival does.

A dead letter stops its process where it is. Each step of a return is caused by the one before, so nothing after a dead letter can have happened yet, and replaying it carries the process on. To keep records with the same key in order, a dead letter can't be replayed while an older one from the same subscription with the same key is still waiting.

Nothing is undone. A replay never tries to make up for anything. If the business needs putting right, such as refunding an order whose stock is gone, that's a separate change for a person to make, and the dead letter is dismissed with a reason saying so.

A subscription's dead letters can also be replayed together, oldest first. That's handy after an outage, or once a fix for whatever made them fail is deployed. One that fails again holds back the others with its key, and they stay waiting.

Why a record failed decides what fixes it:

- It couldn't be read. A reader in one build knows every schema it has recorded, so this means the record came from a newer version, after a rollback for example. Deploy a version that knows the schema, and replay.
- It was read, but the handler refused it. The fix belongs in the code. Either the handler is wrong, or it needs a mapping that turns an older meaning of the event into the current one, which the replay then goes through. The stored record is never edited, since events are kept for good.
- Its meaning changed but not its shape. Nothing fails, so there's no dead letter at all. That has to be caught before deploying, by treating any change to a published event as a contract change ([#25 in the plan](../../PLAN.md#25-a-change-in-what-an-event-means-isnt-caught)).

## Trade-offs

Choreography isn't free. The flow is harder to follow, because no one place describes it. The diagram in [Returns](returns.md) and the tables above are what we pay to make up for that.

The dependencies point the other way. Inventory reacts to sales' events, so it depends on sales' `published` package. With orchestration, sales would depend on inventory instead. [Bounded contexts](contexts.md) has more on this.

Views can be a moment behind. A return comes back from the request with only its first step done, and stock stays held, not sold, for a moment after a checkout completes.

Everything survives a restart. Each node rebuilds its copies from the topics, and the sales report its counts. Each subscription carries on from its group's committed position and handles a few events twice, which the idempotent handlers make harmless.

A position can be kept and read from. `publish` says where a record went. A `LogPosition` can be written as text and read back by its own log with `positionOf`, and `readAll(after)` reads only what came after a set of positions, one for each stream, such as a partition. That's what lets a read model remember how far through a topic it has got, and catch up from there.

A save writes one aggregate's change, and what it tells other contexts, and nothing else. An aggregate is the only boundary the application keeps consistent all at once, so a change that spans aggregates, such as buying a cart, stays a process of separate saves. How the log and the saves work on a real broker is in [Kafka](../infrastructure/kafka.md) and [Kafka Streams](../infrastructure/kafka-streams.md).
