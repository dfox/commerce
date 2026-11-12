# Events, logging and projections

[← README](../README.md)

Application code doesn't log. Everything it does goes to a topic, as it would on Kafka or Pulsar, and everything that needs to see it, the logs, the event log in the UI, the other contexts and the read models, reads the topics. [Processes across contexts](processes.md) describes the topics, the outboxes and relays that fill them, and the consumer groups that read them.

## Every change goes to a topic

| Topic | Holds | Written by | Carries |
|---|---|---|---|
| `sales`, `payments` | Each context's integration events, keyed by their own `key` | Repositories, with the change that causes them. A refund's outcome is saved in `payments` itself | The events |
| `inventory` | Inventory's integration events, keyed by their own `key`. A finished restock is saved here itself | The restock repository | The events |
| `carts`, `checkouts`, `orders`, `products` | Each aggregate's domain events, keyed by its ID. They're where the aggregates are saved | Repositories | The events |
| `stock` | Each product's stock events, keyed by product. They're where its stock is saved | The inventory repository | The events |
| `reservations` | How far each reservation across products has got, keyed by reservation | The reservation repository | The events |
| `payment-webhooks` | What the payment processor did, and each call it refused, keyed by reference. They're also the processor's own records | The processor, one for each call it answers | The events |
| `operations` | Services' events and every error they return, keyed by the service's name | Services, through the `ServiceLog` port | `OperationRecord`, with its payload as JSON |

Each topic's name and key are a `TopicSpec`, and `TopicSpecs` has one for each.

**Saving an event is publishing it**: the topic is where the event is saved. If a change must also reach another context, such as an order telling sales it was placed, a translator publishes that to the sales topic afterwards, from the saved event, so a save writes to one topic. See [Translating a change for other contexts](processes.md#translating-a-change-for-other-contexts). The payment processor saves each call the same way, as the one webhook it sends for it, naming the call's idempotency key, so its records and its answers to repeated calls are rebuilt from its webhooks. The event log in the UI doesn't show the `reservations` topic, since each product's stock events already show what was held, pinned, sold and released. See [Processes](processes.md#topics). Unlike a `SharedFlow`, which drops events when a subscriber falls behind, a topic keeps them until each reader has got to them.

**Services report through a port.** `ServiceLog` is an interface in `service`, with `recordEvent` and `recordError`, and every service takes one. `TopicServiceLog` in infrastructure writes to the operations topic. There's no change to write an error with, so it goes straight to the topic rather than through an outbox. If the topic can't take it, it goes to the application's logger instead, because losing a report mustn't fail the request.

**A topic carries events, and how they're written down is up to its log.** `EventLog<E>` publishes and delivers events as objects, so `InMemoryEventLog` keeps them as they are and never encodes them. A broker's log encodes them in its own format, so the format never reaches the services, the handlers or their tests. A record a log can't read arrives as an `EventDecodeFailed`, so it's retried and then becomes a dead letter like any other failure.

**An operation is written as JSON when it's reported.** There are many kinds of service event and error, and only people read them, so rather than each being its own type on the wire, `TopicServiceLog` turns each into an `OperationRecord`. That holds its `type`, its `level`, the reporting service as its `source`, the message as a JSON `payload` written by Jackson from its class, and a failure's `stackTrace`. The operations topic is only written, since only the logger reads it.

**The operations topic keeps only the newest 10,000 records in each partition**, because every refused request adds one. The others keep everything, as the repositories do.

## Logging

`EventLogger` reads every topic as the consumer group `logger`, one coroutine for each, and writes each record to logback as JSON under the `io.dfox.commerce.EventLogger` logger. `JsonMessages` writes each event in the envelope `{"type", "level", "key", "payload"}` by reflection, with no annotations in the domain, and an operation's envelope is built from its record. That's the only logging in the application's own code. Ktor still logs its own errors.

| Message | Topic | Level |
|---|---|---|
| Domain events, including `PaymentEvent` | Its family's topic | INFO |
| Integration events | Its context's topic | INFO |
| `ServiceEvent` | `operations` | INFO |
| `PaymentFailed` | `payment-webhooks` | WARN |
| `ServiceError` | `operations`, for every error a service returns | WARN |
| `ServiceFailure` | `operations`, for background failures | ERROR, with the stack trace after the JSON |

A caller's error is a warning because the caller caused it and has already been told. A background failure has no caller, so the log is the only place it appears.

An operation's level is decided when it's reported, and an event's when it's logged. Each line is the envelope with the record's topic and position, such as `{"type":"StockReceived","log":"stock","position":"p0@12","key":"…","payload":{…}}`. Being a consumer group, the logger carries on from where it got to, so with a broker it would pick up after a restart, and topics are logged side by side rather than in one global order.

## The event stream over SSE

`GET /events` streams domain events to clients for the event log in the UI. It's a view of the domain, so it carries only domain events, including what the payment processor did and refused, whereas the operations topic is for running the application.

The route reads `DomainEventFeed`, a port in `service` with one flow per family, so that each family's mapping stays exhaustive. `TopicDomainEventFeed` follows each topic with `EventLog.follow`, which belongs to no consumer group: it starts with the newest 5 records in each partition and then gets each new one, as a live view needs. A record it can't read is left out and reported to the operations topic. On Kafka, following a topic takes a consumer and a thread of its own, so every client of `/events` shares one follower for each topic, which runs while any client is connected. A client that connects later starts with the latest records the follower holds, up to 5 for each partition, from any partition. One that falls more than 1000 records behind misses what it fell behind on, rather than holding up the others. If the follower's consumer fails, it starts again a second later from the newest records, which the event log in the UI already drops, since it ignores an event whose ID it has.

SSE fits because the data only flows from server to client, and it works over plain HTTP with browser-managed reconnection *(inferred)*.

- **Merged topics:** the cart, checkout, order, product, stock and payment topics are merged into one endpoint. Neither the merge nor a topic's partitions keep an order across aggregates, so the client sorts events itself.
- **One kind of message:** every event is a default SSE message with its type in the data, so a client gets every event without listing their names.
- **A typed payload:** `api.Event` is a sealed class with one case per domain event, holding only that event's fields, as flat JSON. A new domain event fails the exhaustive `when` in its family's `toApi`, so it can't be left out by accident.
- **Stable IDs:** `{cartId}:{seq}`, `checkout:{checkoutId}:{seq}`, `inventory:{productId}:{seq}`, `product:{productId}:{seq}`, `order:{orderId}:{seq}` and `payment:{seq}`. The prefixes stop the streams colliding, and the client uses the IDs to discard duplicates.
- **Heartbeat:** a comment every 15 seconds keeps idle connections alive *(inferred)*.
- **No `Last-Event-ID` resume:** a reconnecting client gets each topic's newest records again and removes duplicates. Events beyond that window are missed, which suits a diagnostic log *(inferred)*. Positions would make resuming possible, but an ID would have to hold a position for every partition of six topics.
- **The default language:** product text in events is in `en`, because the stream is diagnostic and browsers can't set headers on an `EventSource`.

## Sales, a read model that can be rebuilt

`ProductSales` counts the units sold and the money taken for each product, less what was [refunded](returns.md#whats-reported). It's a separate read model rather than something the repositories hold, which shows three things:

- **It can be thrown away and built again.** It's built from sales' log, which holds every `SaleRecorded` and `RefundIssued`, each order's in the order they were published, and `ProductSales.replay` folds them from nothing as `readAll` streams them, a batch at a time, so only the sales are held in memory. The admin page's "Rebuild from events" button, `POST /admin/sales/rebuild`, does exactly that, and the result is the same as keeping up live, because a read model holds nothing that the events don't. A rebuild reports `SalesRebuilt` to the operations topic, so it's logged.
- **Applying an event twice is harmless.** The report keeps how far through sales' log it has counted, written with the sales themselves, and passes over a record at or before that place. That matters because its [subscription](processes.md) delivers each event at least once, and a rebuild can read an event that the subscription then reaches too. It doesn't need to remember every order to do it. A lock keeps a rebuild and a live event from overlapping part way. With several nodes, each rebuilds the partitions it owns, as in [Running as a cluster](cluster.md#phase-4-in-detail).
- **It can lag.** The `product-sales` subscription hears of a sale after it's saved, so `GET /admin/sales` can be a moment behind, and the Subscriptions view shows by how much. This is the eventual consistency that a separate read store brings. `testFindSalesLagsUntilTheReadModelCatchesUp` shows it directly.

**The revenue total comes from the same sales.** `ProductSales.revenue` adds up every product's revenue, which is the money made from orders less refunds. `ProductSalesReport.followRevenue` gives the current total and then each change, and `GET /admin/revenue` streams it to the admin page through `AdminService.followRevenue`. A sale's total is the sum of its lines, so the total always agrees with the per-product figures, and a rebuild resets both.

The pure fold and the interface, `ProductSalesReport`, are in `service.reporting`, so `AdminService` reads the sales the same way it reads a repository. Keeping it up to date needs a coroutine, so the implementation, `StoredProductSalesReport`, is in `infrastructure.reporting`. It keeps each product's sales and the number of orders in the store, so they survive a restart on Redis, and the total in a `StateFlow`, which is what lets the revenue be followed. A store that's new has none, so they're built from sales' log at start.

## Integration events on the wire

In memory, a topic holds each event as the object it is, so nothing is written down. A broker needs bytes, so on Kafka, `KafkaEventLog` writes every event as Avro with `AvroCodec`. It uses Avro's single-object encoding, which puts a fingerprint of the writer's schema in front of the bytes, and names the record's type in a `commerce.type` header, so a reader knows which generated class to read it as. A reader knows the schemas it was built with, and every earlier version of them, and a record written with any other fails to decode. There's no schema registry: every context is in one process, built from the same IDL, so a registry would add a server without adding a check. Separately deployed services would want one, to share schemas and refuse an incompatible change.

- **The schemas are the contract.** Each topic's records are declared in Avro IDL in `commerce-avro/src/main/avro`, one file per topic, such as `sales.avdl`, with shared types such as `Money` in `common.avdl`. `GenerateAvro`, a task in `build-logic`, turns them into Java classes under `io.dfox.commerce.avro`. Changing a schema changes what other readers can read, so it's a visible change rather than a renamed property.
- **Each event is its own record type**, so its schema can change on its own, and a topic holds several types, as a sealed family does.
- **A mapping per family converts both ways.** `SalesAvro` and the others are in `commerce-avro`, which only Kafka's log and Redis's store use. Writing matches the sealed family exhaustively, so a new event doesn't build until it has a record. Reading checks each value as the domain does, such as `Money.of` and `Sku.of`, and returns `EventDecodeFailed` for a value it refuses or a type the family doesn't have.
- **Values keep their meaning.** IDs use Avro's `uuid` type and times its `timestamp-nanos`, so nothing is rounded. Money is a record of a decimal string and a currency, such as `{"amount": "20.00", "currency": "USD"}`, because Avro's own decimals fix their places in the schema, and the places depend on the currency. Product text is a map keyed by language tag, such as `es-MX`.
- **Operations share one schema.** `OperationRecord` carries a JSON payload, so a new service error needs no schema.
- **Avro only builds classes it trusts** when it reads a record, so that bytes from a topic can't name any class. `trustEventClasses()` adds the generated package, and `AvroCodec` only loads a class named in a header if it's in that package.
- **Every schema an event was written with stays readable.** The topics keep events for good, so `commerce-avro/src/main/resources/avro-history` holds every version of each record that has been released, one file per record. `./gradlew :commerce-avro:recordSchemas` adds the current ones, and `AvroCodec` reads a record written with any of them as the current class. `SchemaHistoryTest` fails if a schema has changed without being recorded, or if the current schema can't read an earlier version, such as when a field is added without a default.
- **`AvroMappingTest` writes every event as Avro bytes and reads it back**, checking that each family has an example of every type, and every enum value and payment error is covered.
- **Stored state uses the same encoding.** A store keeps each aggregate's current state as a record in `stored.avdl`, such as `stored.Cart`, so a repository needn't replay its topic. A `StoredMapping` per kind, such as `StoredCartAvro`, converts both ways, and Redis keeps the record's type in front of its bytes, since it has no headers. Reading checks values as the domain checks input, and rebuilds the aggregate with its `restore` factory, which only infrastructure may call (enforced by `SourceRulesTest`). An aggregate's own invariants throw instead, since only a corrupted store could break them. The records go through the same history as events, and `StoredMappingTest` reads every status back.
