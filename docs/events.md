# Events, logging and projections

[← README](../README.md)

In most applications, logging is something code does as it goes along. A service writes "order placed" to a log file, and if anything else needs to know, it gets told some other way. Here, application code doesn't log at all. Everything it does goes to a topic, as it would on Kafka or Pulsar. Everything that needs to see it reads the topics: the logs, the event log in the UI, the other contexts and the read models. [Processes across contexts](processes.md) describes the topics themselves, and the consumer groups that read them.

## Every change goes to a topic

| Topic | Holds | Written by | Carries |
|---|---|---|---|
| `sales`, `payments` | Each context's integration events, keyed by their own `key` | Repositories, in the same transaction as the change that causes them. A refund's outcome is saved in `payments` itself | The events |
| `inventory` | Inventory's integration events, keyed by their own `key`. A finished restock is saved here itself | The restock repository | The events |
| `carts`, `checkouts`, `orders`, `products`, `attributes`, `product-families`, `showcases` | Each aggregate's domain events, keyed by its ID. They're where the aggregates are saved | Repositories | The events |
| `stock` | Each product's stock events, keyed by product. They're where its stock is saved | The inventory repository | The events |
| `reservations` | How far each reservation across products has got, keyed by reservation | The reservation repository | The events |
| `payment-webhooks` | What the payment processor did, and each call it refused, keyed by the payment, authorization or capture the call was about. They're also the processor's own records | The processor, one for each call it answers | The events |
| `operations` | Services' events and every error they return, keyed by the service's name | Services, through the `ServiceLog` port | `OperationRecord`, with its payload as JSON |

Each topic's name and key are a `TopicSpec`, and `TopicSpecs` has one for each.

Saving an event and publishing it are the same thing, because the topic is where the event is saved. Sometimes a change also has to reach another context, such as an order telling sales it was placed. In that case the save publishes it to the sales topic as well, in the same transaction. [Telling other contexts](processes.md#telling-other-contexts) explains how.

The payment processor saves each call the same way, as the one webhook it sends for that call, naming the call's idempotency key. So its records, and its answers to repeated calls, are rebuilt from its webhooks.

The event log in the UI doesn't show the `reservations` topic. Each product's stock events already show what was held, pinned, sold and released, so it would only repeat them. It doesn't show the `attributes`, `product-families` or `showcases` topics either, since an attribute, a family or a showcase only changes when an admin changes it, and the logger has those. There's more in [Processes](processes.md#topics).

Why topics and not something simpler, such as a `SharedFlow`? A `SharedFlow` drops events when a subscriber falls behind. A topic keeps them until every reader has got to them.

Services report through a port. `ServiceLog` is an interface in `service`, with `recordEvent` and `recordError`, and every service takes one. `TopicServiceLog` in infrastructure writes to the operations topic. An error doesn't come with a change to save, so it goes straight to the topic. If the topic can't take it, it goes to the application's logger instead, because a lost report shouldn't fail the shopper's request.

A topic carries events, and how they're written down is up to its log. `EventLog<E>` publishes and delivers events as objects. The broker's log encodes them in its own format, and that format never reaches the services, the handlers or their tests. If a log can't read a record, it arrives as an `EventDecodeFailed`, so it's retried and then becomes a dead letter like any other failure.

Operations are different, because only people read them. There are many kinds of service event and error, and giving each its own type on the wire would be a lot of schema for something nobody's code reads. So `TopicServiceLog` turns each one into an `OperationRecord` as it's reported. That holds its `type`, its `level`, the reporting service as its `source`, the message as a JSON `payload` written by Jackson from its class, and a failure's `stackTrace`. Nothing reads the operations topic but the logger.

The operations topic keeps its records for 7 days, because every refused request adds one. The other topics keep everything, since they're where the repositories keep their data.

## Logging

`EventLogger` reads every topic as the consumer group `logger`, with one coroutine for each topic, and writes each record to logback as JSON under the `io.dfox.commerce.EventLogger` logger. `JsonMessages` writes each event in the envelope `{"type", "level", "key", "payload"}` by reflection, so the domain needs no annotations. An operation's envelope is built from its record. That's the only logging in the application's own code. Ktor still logs its own errors.

| Message | Topic | Level |
|---|---|---|
| Domain events, including `PaymentEvent` | Its family's topic | INFO |
| Integration events | Its context's topic | INFO |
| `ServiceEvent` | `operations` | INFO |
| `PaymentFailed` | `payment-webhooks` | WARN |
| `ServiceError` | `operations`, for every error a service returns | WARN |
| `ServiceFailure` | `operations`, for background failures | ERROR, with the stack trace after the JSON |

A caller's error is only a warning. The caller caused it and has already been told, so there's nothing for an operator to do. A background failure has no caller, so the log is the only place it shows up, and it's an error.

An operation's level is decided when it's reported, and an event's when it's logged. Each line is the envelope with the record's topic and position, and its correlation ID if it has one, such as `{"type":"StockReceived","log":"stock","position":"p0@12","correlationId":"…","key":"…","payload":{…}}`. Searching for a `correlationId` finds everything one request caused, as [Following a request](processes.md#following-a-request) explains. Since the logger is a consumer group, it carries on from where it got to. With a broker, that means it picks up where it left off after a restart. It also means topics are logged side by side, not in one global order.

## The event stream over SSE

`GET /events` streams domain events to the event log page. It's a view of the domain, so it carries only domain events, including what the payment processor did and refused. The operations topic is about running the application, so it isn't included.

The route reads `DomainEventFeed`, a port in `service` with one flow per family, so that each family's mapping stays exhaustive. `TopicDomainEventFeed` follows each topic with `EventLog.follow`, which doesn't belong to any consumer group. It starts with the newest 5 records in each partition and then gets each new one, which is what a live view needs. A record it can't read is left out and reported to the operations topic.

On Kafka, following a topic takes a consumer and a thread of its own. If every browser tab had its own followers, a handful of tabs would tie up a lot of threads. So every client of `/events` shares one follower for each topic, which runs while any client is connected. A client that connects later starts with the latest records the follower holds, up to 5 for each partition. A client that falls more than 1000 records behind misses what it fell behind on, so one slow client can't hold up the others. If the follower's consumer fails, it starts again a second later from the newest records. The event log in the UI already drops events whose ID it has seen, so the overlap doesn't show.

SSE fits here because the data only flows from server to client, and it works over plain HTTP with reconnection handled by the browser *(inferred)*. A few details of how it's used:

- The cart, checkout, order, product, stock and payment topics are merged into one endpoint. Neither the merge nor a topic's partitions keep events in order across aggregates, so the client sorts them itself.
- Every event is a default SSE message with its type in the data, so a client gets every event without having to list their names.
- `api.Event` is a sealed class with one case per domain event, holding only that event's fields, as flat JSON. A new domain event fails the exhaustive `when` in its family's `toApi`, so it can't be left out by accident.
- IDs are stable: `{cartId}:{seq}`, `checkout:{checkoutId}:{seq}`, `inventory:{productId}:{seq}`, `product:{productId}:{seq}`, `order:{orderId}:{seq}` and `payment:{idempotencyKey}`, since each webhook answers one call. The prefixes stop the streams colliding, and the client uses the IDs to drop duplicates.
- A comment every 15 seconds keeps idle connections alive *(inferred)*.
- There's no resuming with `Last-Event-ID`. A reconnecting client gets each topic's newest records again and removes the duplicates, and events from before that window are missed. That's fine for a diagnostic log *(inferred)*. Positions would make resuming possible, but an ID would have to hold a position for every partition of six topics.
- Product text in events is in the default language, `en`. The stream is diagnostic, and browsers can't set headers on an `EventSource` anyway.

## Sales, a read model that can be rebuilt

Most of the reads in this application come straight from the repositories. `ProductSales` is the exception, and it's there to show what a separate read model involves. It counts the units sold and the money taken for each product, less what was [refunded](returns.md#whats-reported). There are three things to notice about it.

First, it can be thrown away and built again. It's built from sales' log, which holds every `SaleRecorded` and `RefundIssued`, each order's in the order they were published. The admin page's "Rebuild from events" button, `POST /admin/sales/rebuild`, counts them all again from nothing. The result is the same as keeping up live, because a read model holds nothing the events don't. A rebuild reports `SalesRebuilt` to the operations topic, so it's logged.

Second, each sale is counted once. A sale is published exactly once, in the transaction that saves its order, and the report is a Kafka Streams topology, which commits a task's place in its input, its stores and what it writes in one transaction. So a sale is never counted twice, even when a node stops part way through counting it.

Third, it can lag. The report hears of a sale after it's saved, so `GET /admin/sales` can be a moment behind. Its Kafka Streams reports how far it is behind sales' log, which Grafana's dashboard shows beside the subscriptions' lag, as [Telemetry](telemetry.md) explains. This is the eventual consistency that a separate read model brings.

The revenue total comes from the same sales. `ProductSales.revenue` is the money made from orders less refunds, and each sale or refund changes it by its lines' totals, as it changes each product's revenue. `ProductSalesReport.followRevenue` gives the current total and then each change, and `GET /admin/revenue` streams it to the admin page through `AdminService.followRevenue`. A sale's total is the sum of its lines, so the total always agrees with the figures for each product, and a rebuild resets both.

The pure fold and the interface, `ProductSalesReport`, are in `service.reporting`, so `AdminService` reads the sales the same way it reads a repository. The implementation, `StreamsProductSalesReport`, is in `commerce-kafka`.

`ProductSalesTopology` is the counting. Each partition of sales' log goes through `Admit`, which leaves out what changes no sales, and then through a topic of one partition, so that one task, `Count`, counts every sale, since the totals and the order of the best sellers span them all. `Count` keeps each product's line and the totals in Streams' own stores, which Kafka backs up in topics of their own, and writes each change to a compacted report topic. Every node reads that topic into a `GlobalKTable`, so any node answers a read from its own copy. A `ProductSales` only holds the products that the event being counted changes, so counting a sale reads a few lines, however big the catalog.

The list on the admin page is the best seller first, and it's read a page at a time. The report is keyed so that a range read gives the best sellers in order: each product's place is its units sold and its ID, written so they sort the best first, and counting a sale moves the product along. `GET /admin/sales` reads a page of places and the lines they name, and `GET /admin/sales/summary` reads the orders and the revenue.

A rebuild is a new generation. `rebuild` starts the topology again under a new application ID, beside the one being read, so reads carry on while it runs, and waits until its report has got as far through each partition as the log had when it began. That's what `Count`'s positions in the report are for: every record goes on to `Count`, with its value only if it counts, so the position moves on past what changes nothing. Offsets alone couldn't say, since the topic between the two steps is written in transactions, and each transaction's marker takes an offset of its own. Then the new report is marked ready, this node reads it, and the generation goes in a topic that every node follows, moving once its own copy is ready. The topics of the generation it replaced are left for `reset.sh`, which is [#71 in the plan](../PLAN.md#71-a-rebuilt-streams-sales-report-leaves-its-old-generations-topics).

There's a cost to running it. Each node keeps the stores of the tasks it runs on disk, under a directory of its own, and a node that takes a task over rebuilds its stores from their topics before it counts again. A brand new generation reads the whole of sales' log before it's ready.

`ProductSalesTopologyTest` runs the topology without a broker, with `TopologyTestDriver`, and `StreamsProductSalesReportTest` runs the report on a real one, including a rebuild that a second node moves to. The service tests read the same topology in-process, through `DrivenProductSalesReport`, which takes in sales' log before each read. `ClusterOnKafkaTest` runs two whole nodes and checks that each counts a purchase.

## Integration events on the wire

A broker needs bytes. So on Kafka, `KafkaEventLog` writes every event as Avro with `AvroCodec`. It uses Avro's single-object encoding, which puts a fingerprint of the writer's schema in front of the bytes, and names the record's type in a `commerce.type` header, so a reader knows which generated class to read it as. A reader knows the schemas it was built with, plus every earlier version of them, and a record written with any other schema fails to decode.

There's no schema registry. Every context runs in one process, built from the same IDL, so a registry would add a server without adding a check. If the contexts were deployed separately, that would change. They'd want a registry to share schemas and to refuse an incompatible change.

The schemas are the contract. Each topic's records are declared in Avro IDL in `commerce-avro/src/main/avro`, one file per topic, such as `sales.avdl`, with shared types such as `Money` in `common.avdl`. `GenerateAvro`, a task in `build-logic`, turns them into Java classes under `io.dfox.commerce.avro`. Changing a schema changes what other readers can read, so it shows up as a schema change in review, where a renamed Kotlin property could slip by unnoticed.

Each event is its own record type, so its schema can change on its own, and a topic holds several types, as a sealed family does.

A mapping for each family converts both ways. `SalesAvro` and the others are in `commerce-avro`, which only Kafka's log and Kafka Streams' topologies use. Writing matches the sealed family exhaustively, so a new event doesn't build until it has a record. Reading checks each value as the domain does, with `Money.of` and `Sku.of` for example, and returns `EventDecodeFailed` for a value it refuses or a type the family doesn't have.

Values keep their meaning. IDs use Avro's `uuid` type and times its `timestamp-nanos`, so nothing is rounded. Money is a record of a decimal string and a currency, such as `{"amount": "20.00", "currency": "USD"}`. Avro's own decimals fix their number of places in the schema, and the number of places depends on the currency, so they don't fit. Product text is a map keyed by language tag, such as `es-MX`.

Operations share one schema. `OperationRecord` carries a JSON payload, so a new service error doesn't need a schema change.

Avro only builds classes it trusts when it reads a record, so that bytes from a topic can't name any class they like. `trustEventClasses()` adds the generated package, and `AvroCodec` only loads a class named in a header if it's in that package.

Every schema an event was ever written with stays readable. The topics keep events for good, so `commerce-avro/src/main/resources/avro-history` holds every released version of each record, one file per record. `./gradlew :commerce-avro:recordSchemas` adds the current ones, and `AvroCodec` reads a record written with any of them as the current class. `SchemaHistoryTest` fails if a schema has changed without being recorded, or if the current schema can't read an earlier version, which is what happens when a field is added without a default.

`AvroMappingTest` writes every event as Avro bytes and reads it back. It checks that each family has an example of every type, and that every enum value and payment error is covered.

Stored state uses the same encoding. Kafka Streams keeps each aggregate's current state as a record in `stored.avdl`, such as `stored.Cart`, in its stores and its state topics, so a repository doesn't have to replay its topic. A `StoredMapping` for each kind, such as `StoredCartAvro`, converts both ways, and each value keeps the record's type in front of its bytes, since a store's values have no headers. Reading checks values as the domain checks input, and rebuilds the aggregate with its `restore` factory, which only infrastructure may call (`SourceRulesTest` enforces this). If an aggregate's own invariants fail, it throws, since only corrupted state could cause that. The stored records go through the same history as events, and `StoredMappingTest` reads every status back.
