# Events, logging and projections

[← README](../../README.md)

In most applications, logging is something code does as it goes along. A service writes "order placed" to a log file, and if anything else needs to know, it gets told some other way. Here, application code doesn't log at all. Everything it does goes to a topic, as it would on Kafka or Pulsar. Everything that needs to see it reads the topics: the logs, the event log in the UI, the other contexts and the read models. [Processes across contexts](processes.md) describes the topics themselves, and the consumer groups that read them.

## Every change goes to a topic

| Topic | Holds | Written by | Read by |
|---|---|---|---|
| `sales` | Sales' integration events, keyed by their own `key`, such as the order | Repositories, in the same transaction as the change that causes them | Inventory and payments, the sales report and the logger |
| `inventory` | Inventory's integration events, keyed by their own `key`. A finished restock is saved here itself | The restock repository | Sales and the logger |
| `payments` | Payments' integration events, keyed by the refund's reference. A refund's outcome is saved here itself | The refund repository | Sales and the logger |
| `carts`, `checkouts`, `orders` | Each aggregate's domain events, keyed by its ID. They're where the aggregates are saved | Repositories | `/events`, the entity log and the logger |
| `shoppers` | Each shopper's events, keyed by their ID, which say which cart they're using and which wait to be merged into it | The shopper repository | The logger |
| `products` | Each product's events, keyed by its ID. They're where products are saved | The product repository | The product search, `/events`, the entity log and the logger |
| `product-families` | Each family's events, keyed by its ID | The family repository | The product search, the entity log and the logger |
| `attributes`, `showcases` | Each aggregate's domain events, keyed by its ID | Repositories | The entity log and the logger |
| `stock` | Each product's stock events, keyed by product. They're where its stock is saved | The inventory repository | `/events` and the logger |
| `reservations` | How far each reservation across products has got, keyed by reservation | The reservation repository | The entity log and the logger |
| `payment-webhooks` | What the payment processor did, and each call it refused, keyed by the payment, authorization or capture the call was about. They're also the processor's own records | The processor, one for each call it answers | Sales, which finishes a sale from its capture, `/events` and the logger |
| `dead-letters` | Each record a subscription gave up on, and what a person did about it, keyed by the dead letter's ID | The dead letter repository | The admin page and the logger |
| `operations` | Services' events and every error they return, as `OperationRecord`s with a JSON payload, keyed by the service's name | Services, through the `ServiceLog` port | The logger |

Every topic is also read by the [index of records](processes.md#finding-what-a-request-did), which finds a record by the work it was written for. Each topic's name and key are a `TopicSpec`, and `TopicSpecs` has one for each.

Saving an event and publishing it are the same thing, because the topic is where the event is saved. Sometimes a change also has to reach another context, such as an order telling sales it was placed. In that case the save publishes it to the sales topic as well, in the same transaction. [Telling other contexts](processes.md#telling-other-contexts) explains how.

The payment processor saves each call the same way, as the one webhook it sends for that call, naming the call's idempotency key. So its records, and its answers to repeated calls, are rebuilt from its webhooks.

The event log in the UI doesn't show the `reservations` topic. Each product's stock events already show what was held, pinned, sold and released, so it would only repeat them. It doesn't show the `attributes`, `product-families` or `showcases` topics either, since an attribute, a family or a showcase only changes when an admin changes it, and the logger has those. [Processes](processes.md#topics) says how each kind of reader reads a topic.

Why topics and not something simpler, such as a `SharedFlow`? A `SharedFlow` drops events when a subscriber falls behind. A topic keeps them until every reader has got to them.

Services report through a port. `ServiceLog` is an interface in `service`, with `recordEvent` and `recordError`, and every service takes one. `TopicServiceLog` in infrastructure writes to the operations topic. An error doesn't come with a change to save, so it goes straight to the topic. If it can't be written as JSON, or the topic can't take it, it goes to the application's logger instead, because a lost report shouldn't fail the shopper's request.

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

Following a topic ties up a consumer on the broker, so every client of `/events` shares one follower for each topic, rather than each browser tab having its own, which runs while any client is connected. A client that connects later starts with the latest records the follower holds, up to 5 for each partition. A client that falls more than 1000 records behind misses what it fell behind on, so one slow client can't hold up the others. If the follower's consumer fails, it starts again a second later from the newest records. The event log in the UI already drops events whose ID it has seen, so the overlap doesn't show.

SSE fits here because the data only flows from server to client, and it works over plain HTTP with reconnection handled by the browser *(inferred)*. A few details of how it's used:

- The cart, checkout, order, product, stock and payment topics are merged into one endpoint. Neither the merge nor a topic's partitions keep events in order across aggregates, so the client sorts them itself.
- Every event is a default SSE message with its type in the data, so a client gets every event without having to list their names.
- `api.Event` is a sealed class with one case per domain event, holding only that event's fields, as flat JSON. A new domain event fails the exhaustive `when` in its family's `toApi`, so it can't be left out by accident.
- Each event is sent with who it was for, as `actor`, and the subscription or job that wrote it, as `via`, beside its own fields, which [Who acted](processes.md#who-acted) explains. `RecordedEvent` writes them that way, so a client reads an event with two more fields.
- IDs are stable. Each is an aggregate's ID and the event's sequence number, with a prefix for its stream, such as `checkout:{checkoutId}:{seq}`, or a webhook's idempotency key, since each webhook answers one call. The prefixes stop the streams colliding, and the client uses the IDs to drop duplicates. [`EventRouting`](../../commerce-http/src/main/kotlin/io/dfox/commerce/http/EventRouting.kt) makes them.
- A comment every 15 seconds keeps idle connections alive *(inferred)*.
- There's no resuming with `Last-Event-ID`. A reconnecting client gets each topic's newest records again and removes the duplicates, and events from before that window are missed. That's fine for a diagnostic log *(inferred)*. Positions would make resuming possible, but an ID would have to hold a position for every partition of six topics.
- Product text in events is in the default language, `en`. The stream is diagnostic, and browsers can't set headers on an `EventSource` anyway.

## Sales, a read model that can be rebuilt

Most of the reads in this application come straight from the repositories. `ProductSales` is the exception, and it's there to show what a separate read model involves. It counts the units sold and the money taken for each product, less what was [refunded](returns.md#whats-reported). There are three things to notice about it.

First, it can be thrown away and built again. It's built from sales' log, which holds every `SaleRecorded` and `RefundIssued`, each order's in the order they were published. The admin page's "Rebuild from events" button, `POST /admin/sales/rebuild`, counts them all again from nothing. The result is the same as keeping up live, because a read model holds nothing the events don't. A rebuild reports `SalesRebuilt` to the operations topic, so it's logged.

Second, each sale is counted once. A sale is published exactly once, in the transaction that saves its order, and the report counts it in one transaction with its place in sales' log. So a sale is never counted twice, even when a node stops part way through counting it.

Third, it can lag. The report hears of a sale after it's saved, so `GET /admin/sales` can be a moment behind. It reports how far it is behind sales' log, which Grafana's dashboard shows beside the subscriptions' lag, as [Telemetry](../operating/telemetry.md) explains. This is the eventual consistency that a separate read model brings.

The revenue total comes from the same sales. `ProductSales.revenue` is the money made from orders less refunds, and each sale or refund changes it by its lines' totals, as it changes each product's revenue. `ProductSalesReport.followRevenue` gives the current total and then each change, and `GET /admin/revenue` streams it to the admin page through `AdminService.followRevenue`. A sale's total is the sum of its lines, so the total always agrees with the figures for each product, and a rebuild resets both.

The pure fold and the interface, `ProductSalesReport`, are in `service.reporting`, so `AdminService` reads the sales the same way it reads a repository. The implementation, `StreamsProductSalesReport`, is in `commerce-kafka`, and [Kafka Streams](../infrastructure/kafka-streams.md#the-sales-report) explains how it counts.

The list on the admin page is the best seller first, and it's read a page at a time. Each product's place in it is its units sold and its ID, so counting a sale moves the product along. `GET /admin/sales` reads a page of places and the lines they name, and `GET /admin/sales/summary` reads the orders and the revenue.

A rebuild counts into a new report beside the one being read, so reads carry on while it runs, and every node moves over to it once its own copy has caught up.

## Events on the wire

The topics keep events for good, so an event written years ago has to stay readable by the code that runs today. Each event's shape is declared in a schema, separate from its Kotlin class, so a change to what other readers can read shows up as a schema change in review. Every earlier version of each schema is kept, and the build refuses a change that can't read them, such as a new field without a default. How the log writes events down, and the history that keeps them readable, are in [Kafka](../infrastructure/kafka.md#avro).
