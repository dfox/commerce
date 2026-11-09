# Events, logging and projections

[← README](../README.md)

Application code doesn't log. Its state and actions are all published as events and errors, and everything that needs to see them, the logs, the event log in the UI and the revenue projection, subscribes.

## Publishing happens at the repository

Each repository owns a `SharedFlow` of its events, and publishes an event only after it's saved, because that's the one place that knows it really was. Services expose it, as in `cartRepository.events`, and publish their own events and errors on `serviceEvents` and `errors` flows.

Every flow comes from `eventFlow()` in `service`:

- **Replay of 5**, so a new subscriber gets the most recent events.
- **A buffer of 1024**, so a burst doesn't make publishers wait.
- **`DROP_OLDEST`**, so publishing never suspends. A subscriber more than 1024 events behind loses the oldest.

## Logging

`Dependencies.events` merges every flow into one stream, and `launchEventLogger` writes it to logback as JSON under the `io.dfox.commerce.EventLogger` logger. That's the only logging in the application's own code. Ktor still logs its own errors.

| Message | Published by | Level |
|---|---|---|
| Domain events | Repositories | INFO |
| `PaymentEvent` | The payment processor's `events` flow | INFO |
| `ServiceEvent` | A service's `serviceEvents` flow | INFO |
| `PaymentFailed` | The payment processor's `errors` flow | WARN |
| `ServiceError` | A service's `errors` flow, for every error it returns | WARN |
| `ServiceFailure` | A service's `errors` flow, for background failures | ERROR, with the cause |

A caller's error is a warning because the caller caused it and has already been told. A background failure has no caller, so the log is the only place it appears.

The stream has no message type of its own, so nothing on it needs to know about it. The logger chooses each level from the message's type, and decides how each becomes JSON, adding a `type` field, so the domain needs no serialization annotations. For example: `{"type":"StockReceived","productId":"…","sequenceNumber":1,"createdAt":"…","quantity":3}`.

## The event stream over SSE

`GET /events` streams domain events to clients for the event log in the UI. It's a view of the domain, so it carries only domain events, including what the payment processor did and refused, whereas the logged stream is for operating the application.

SSE fits because the data only flows from server to client, and it works over plain HTTP with browser-managed reconnection *(inferred)*.

- **Merged streams:** cart, inventory, product and order events, and the payment processor's events and failures, are merged into one endpoint. The merge doesn't guarantee an order across flows, so the client sorts events itself.
- **One kind of message:** every event is a default SSE message with its type in the data, so a client gets every event without listing their names.
- **A typed payload:** `api.Event` is a sealed class with one case per domain event, holding only that event's fields, as flat JSON. A new domain event fails the exhaustive `when` in its family's `toApi`, so it can't be left out by accident.
- **Stable IDs:** `{cartId}:{seq}`, `checkout:{checkoutId}:{seq}`, `inventory:{productId}:{seq}`, `product:{productId}:{seq}`, `order:{orderId}:{seq}` and `payment:{seq}`. The prefixes stop the streams colliding, and the client uses the IDs to discard duplicates.
- **Heartbeat:** a comment every 15 seconds keeps idle connections alive *(inferred)*.
- **No `Last-Event-ID` resume:** a reconnecting client gets each flow's replay and removes duplicates. Events beyond that window are missed, which suits a diagnostic log *(inferred)*.
- **The default language:** product text in events is in `en`, because the stream is diagnostic and browsers can't set headers on an `EventSource`.

## Revenue

`RevenueService` shows how an event stream can project data from across the system. Its `revenue` subscription sums every `SaleRecorded` in sales' log, less each `RefundIssued`, into a running total that `GET /admin/revenue` streams to the admin page as orders are placed. It counts each sale and refund once, because a subscription can deliver an event twice.

## Sales, a read model that can be rebuilt

`ProductSales` counts the units sold and the money taken for each product, less what was [refunded](returns.md#whats-reported). It's a separate read model rather than something the repositories hold, which shows three things that the revenue total doesn't:

- **It can be thrown away and built again.** It's built from sales' log, which holds every `SaleRecorded` and `RefundIssued`, each order's in the order they were published, and `ProductSales.replay` folds them from nothing. The admin page's "Rebuild from events" button, `POST /admin/sales/rebuild`, does exactly that, and the result is the same as keeping up live, because a read model holds nothing that the events don't. A rebuild publishes `SalesRebuilt` on `AdminService.serviceEvents`, so it's logged.
- **Applying an event twice is harmless.** `ProductSales` remembers the sales and refunds it has counted and ignores one it has already seen. That matters because its [subscription](processes.md) delivers each event at least once, and a rebuild can read an event that the subscription then reaches too. A lock keeps a rebuild and a live event from overlapping part way.
- **It can lag.** The `product-sales` subscription hears of a sale after it's saved, so `GET /admin/sales` can be a moment behind, and the Subscriptions view shows by how much. This is the eventual consistency that a separate read store brings. `testFindSalesLagsUntilTheReadModelCatchesUp` shows it directly.

The pure fold and the interface, `ProductSalesReadModel`, are in `service.reporting`, so `AdminService` reads the sales the same way it reads a repository. Keeping it up to date needs a coroutine, so the implementation is in `infrastructure.reporting`, beside `RevenueService`.

## Integration events on the wire

A context's log holds its integration events as JSON, so another context, or another service, can read them without sharing any code. Each is written in an envelope:

```json
{"type": "SaleRecorded", "version": 1, "key": "<order ID>", "payload": {"orderId": "…", "lines": […], "total": {"amount": "20.00", "currency": "USD"}}}
```

- **Written by hand.** `SalesEventCodec`, `InventoryEventCodec` and `PaymentsEventCodec`, in each context's infrastructure package, write and read each payload field by field, on top of `JsonEventCodec`. Reflection would let a renamed property quietly change the contract.
- **Each type has a version.** A reader matches on the type and version, so a new version can be read beside the old one, and a reader can upgrade an old one. A version it doesn't know returns `EventDecodeFailed`, so the record is tried again and then parked rather than misread.
- **Money is a decimal string with its currency**, as the HTTP API writes it, and IDs are strings.
- **Contract tests pin each type to its JSON.** `SalesEventCodecTest` and the others check that each event is written as its golden JSON and read back from it. A change that breaks one needs a new version instead.

`EventLogger` logs each record as its envelope, with its log and position, such as `{"type":"StockRestocked","log":"inventory","position":"p1@7",…}`.
