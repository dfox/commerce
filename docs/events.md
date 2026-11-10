# Events, logging and projections

[← README](../README.md)

Application code doesn't log. Everything it does goes to a topic, as it would on Kafka or Pulsar, and everything that needs to see it, the logs, the event log in the UI, the other contexts and the read models, reads the topics. [Processes across contexts](processes.md) describes the topics, the outboxes and relays that fill them, and the consumer groups that read them.

## Every change goes to a topic

| Topic | Holds | Written by | Encoded by |
|---|---|---|---|
| `sales`, `inventory`, `payments` | Each context's integration events, keyed by their own `key` | Repositories, through an outbox | `EventCodecs` |
| `carts`, `checkouts`, `orders`, `products`, `stock` | Each aggregate's domain events, keyed by its ID | Repositories, through an outbox | `EventCodecs` |
| `payment-webhooks` | What the payment processor did, and each call it refused, keyed by reference | The processor, which queues them as a vendor queues webhooks | `EventCodecs` |
| `operations` | Services' events and every error they return, keyed by the service's name | Services, through the `ServiceLog` port | `JsonMessages` |

**A repository puts its events in an outbox under the same lock as the save**, so an event is only sent once it really was saved, and with a database none would be lost if the process stopped before it was sent. Unlike a `SharedFlow`, which drops events when a subscriber falls behind, a topic keeps them until each reader has got to them.

**Services report through a port.** `ServiceLog` is an interface in `service`, with `recordEvent` and `recordError`, and every service takes one. `TopicServiceLog` in infrastructure writes to the operations topic. There's no change to write an error with, so it goes straight to the topic rather than through an outbox. If the topic can't take it, it goes to the application's logger instead, because losing a report mustn't fail the request.

**Every message is written by Jackson from its class.** `JsonMessages` writes each one in the envelope `{"type", "level", "key", "payload"}`, and a failure adds its `stackTrace`. It needs no annotations in the domain. An `EventCodec` reads an event back as the type its envelope names, from its family's sealed subclasses, such as every `SalesIntegrationEvent`, and `EventCodecs` has one for each topic. Computed properties, such as an order's `total`, are written for people to read and ignored when read back. The operations topic is only written, since only the logger reads it.

**The operations topic keeps only the newest 10,000 records in each partition**, because every refused request adds one. The others keep everything, as the repositories do.

## Logging

`EventLogger` reads every topic as the consumer group `logger` and writes each record to logback as JSON under the `io.dfox.commerce.EventLogger` logger. That's the only logging in the application's own code. Ktor still logs its own errors.

| Message | Topic | Level |
|---|---|---|
| Domain events, including `PaymentEvent` | Its family's topic | INFO |
| Integration events | Its context's topic | INFO |
| `ServiceEvent` | `operations` | INFO |
| `PaymentFailed` | `payment-webhooks` | WARN |
| `ServiceError` | `operations`, for every error a service returns | WARN |
| `ServiceFailure` | `operations`, for background failures | ERROR, with the stack trace after the JSON |

A caller's error is a warning because the caller caused it and has already been told. A background failure has no caller, so the log is the only place it appears.

The level is decided when a message is written, and goes in its envelope, since the logger only sees JSON. Each line is the envelope with the record's topic and position, such as `{"type":"StockReceived","log":"stock","position":"p0@12","key":"…","payload":{…}}`. Being a consumer group, the logger carries on from where it got to, so with a broker it would pick up after a restart, and topics are logged side by side rather than in one global order.

## The event stream over SSE

`GET /events` streams domain events to clients for the event log in the UI. It's a view of the domain, so it carries only domain events, including what the payment processor did and refused, whereas the operations topic is for running the application.

The route reads `DomainEventFeed`, a port in `service` with one flow per family, so that each family's mapping stays exhaustive. `TopicDomainEventFeed` follows each topic with `EventLog.follow`, which belongs to no consumer group: it starts with the newest 5 records in each partition and then gets each new one, as a live view needs. A record it can't read is left out and reported to the operations topic.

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

- **It can be thrown away and built again.** It's built from sales' log, which holds every `SaleRecorded` and `RefundIssued`, each order's in the order they were published, and `ProductSales.replay` folds them from nothing. The admin page's "Rebuild from events" button, `POST /admin/sales/rebuild`, does exactly that, and the result is the same as keeping up live, because a read model holds nothing that the events don't. A rebuild reports `SalesRebuilt` to the operations topic, so it's logged.
- **Applying an event twice is harmless.** `ProductSales` remembers the sales and refunds it has counted and ignores one it has already seen. That matters because its [subscription](processes.md) delivers each event at least once, and a rebuild can read an event that the subscription then reaches too. A lock keeps a rebuild and a live event from overlapping part way.
- **It can lag.** The `product-sales` subscription hears of a sale after it's saved, so `GET /admin/sales` can be a moment behind, and the Subscriptions view shows by how much. This is the eventual consistency that a separate read store brings. `testFindSalesLagsUntilTheReadModelCatchesUp` shows it directly.

**The revenue total comes from the same sales.** `ProductSales.revenue` adds up every product's revenue, which is the money made from orders less refunds. `ProductSalesReport.followRevenue` gives the current total and then each change, and `GET /admin/revenue` streams it to the admin page through `AdminService.followRevenue`. A sale's total is the sum of its lines, so the total always agrees with the per-product figures, and a rebuild resets both.

The pure fold and the interface, `ProductSalesReport`, are in `service.reporting`, so `AdminService` reads the sales the same way it reads a repository. Keeping it up to date needs a coroutine, so the implementation, `InMemoryProductSalesReport`, is in `infrastructure.reporting`. It keeps the sales in a `StateFlow`, which is what lets the revenue be followed.

## Integration events on the wire

A context's topic holds its integration events as JSON, so another context could read them without sharing any code. They're written like any other message:

```json
{"type": "SaleRecorded", "level": "INFO", "key": "<order ID>", "payload": {"orderId": "…", "lines": […], "total": {"amount": 20.00, "currency": "USD"}}}
```

- **The classes are the contract.** The JSON follows each event's class in its context's `published` package, so changing a published event changes what's on the topic. That's simpler than writing each payload by hand, at the cost of nothing keeping the shape stable on its own *(inferred)*: a renamed property changes the contract quietly, and a record written before the change can no longer be read.
- **A type a reader doesn't know returns `EventDecodeFailed`**, so the record is tried again and then parked rather than misread.
- **Money keeps its decimal places.** Its amount is written as a number, such as `20.00`, and read back exactly, since `Money` refuses `20.0` for dollars.
- **`EventCodecTest` reads each integration event back as it was written**, along with domain events that have private constructors, exact money and nested errors.
