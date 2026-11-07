# Commerce Example

An e-commerce application which demonstrates DDD and CQRS concepts.

It's an example application, and that explains much of what it does and doesn't include. Most of the reasoning below comes from the code comments and the tests. Where nothing records why a choice was made, the reasoning is marked *(inferred)*: it's a reading of the code rather than a stated intent, so treat it as a question to check. [Known gaps and open questions](#known-gaps-and-open-questions) lists gaps and inconsistencies found while writing this.

## Contents

1. [Purpose and scope](#purpose-and-scope)
2. [Building and running](#building-and-running)
3. [Features](#features)
4. [Architecture](#architecture)
5. [Domain model](#domain-model)
6. [Event sourcing and persistence](#event-sourcing-and-persistence)
7. [Concurrency](#concurrency)
8. [Inventory and reservations](#inventory-and-reservations)
9. [Checkout](#checkout)
10. [Error handling](#error-handling)
11. [HTTP API and event stream](#http-api-and-event-stream)
12. [Frontend](#frontend)
13. [Testing](#testing)
14. [Known gaps and open questions](#known-gaps-and-open-questions)

---

## Purpose and scope

**Implemented:** a product catalogue with prices and translated text, a cart, stock tracking, time-limited stock reservations, a checkout flow, orders and their history, a live event log, a React UI over all of them, and a separate admin page for editing products and stock.

**Deliberately or currently absent:**

| Absent | How the application behaves instead |
|---|---|
| Payment | `CheckoutService.finishCompletion` marks where it would go. Completing a checkout means it succeeded. |
| Persistence | Every repository is in-memory, so a restart resets everything. |
| Users and authentication | There is one seeded cart, and its ID is hard-coded in `App.tsx`. Anyone who can reach the server can use `/admin`, which is accepted because this is a demonstration. |
| Discounts, tax, shipping and other currencies | A checkout's total is its unit prices times its quantities, in USD. |
| Deleting products | Carts and reservations refer to products, so products stay. Removing all of a product's stock stops new sales, although it stays listed as out of stock. |

---

## Building and running

To build or run the project, use one of the following tasks:

| Task | Description |
|------|-------------|
| `./gradlew test`    | Run the tests     |
| `./gradlew build`   | Build the project |
| `./gradlew run`     | Run the server    |

If the server starts successfully, you'll see the following output:
```
2024-12-04 14:32:45.584 [main] INFO  Application - Application started in 0.303 seconds.
2024-12-04 14:32:45.682 [main] INFO  Application - Responding at http://0.0.0.0:8080
```

### How the build works

The React app lives in `frontend/`, with the shop and the admin page as separate bundles. Gradle downloads Node, builds the app and packages it into the server's resources, so they're served at http://localhost:8080/ and http://localhost:8080/admin with no separate step.

Gradle owns the whole build, so there's no separate frontend step:

- The `node-gradle` plugin downloads a pinned Node version, so developers don't need Node installed.
- `buildFrontend` runs `tsc --noEmit` followed by esbuild, which builds the shop and the admin page as separate bundles, with declared inputs and outputs so Gradle can skip it when nothing changed.
- `processResources` copies the output into `static`, and Ktor serves it from the classpath.
- The Node repository is declared in `settings.gradle.kts`, with `distBaseUrl = null`, because a repository added by the plugin at project level would take precedence over those in settings.

Serving the frontend from the backend means the same origin in development and production, so no CORS or proxy configuration is needed.

### Working on the frontend

To work on the frontend, run `./gradlew run` in one terminal and `./gradlew -t processResources` in another. Gradle rebuilds the app whenever a frontend file changes, without restarting the server, and you refresh the browser to see the result.

There's no dev server or proxy, so the trade-off is no hot reloading in exchange for fewer tools and a single development path *(inferred)*.

---

## Features

An overview of what the application does. The sections after this explain how and why.

### Inventory and checkout

Every stock change is recorded in a ledger of `StockReceived`, `StockReserved`, `StockReleased` and `StockCommitted` events. A product's available stock is what's on hand minus what's reserved.

1. **Adding to a cart** checks availability but holds nothing, so two carts can both add the last unit.
2. **Starting a checkout** reserves everything in the cart for 10 minutes, or nothing if any item is short. The cart can't be changed until the checkout ends.
3. **Completing a checkout** empties the cart, places an order that keeps what was bought and its prices, and turns the reservation into a sale. Payment isn't implemented, so completing a checkout means that it succeeded.
4. **Cancelling or expiring** returns the stock. An expired reservation's stock counts as available straight away, and a sweep releases the reservation within 5 seconds.

### Pricing

Every product has a price in USD. The cart always shows current prices, and starting a checkout fixes the prices for as long as that checkout lasts, so a later price change doesn't affect what the shopper pays. Money is sent as a decimal string in dollars, such as `{"amount":"30.00","currency":"USD"}`, and the client formats it for the chosen language. Prices have no upper limit.

### Admin

The admin page at http://localhost:8080/admin creates and edits products and changes stock. It has no authentication, so anyone who can reach the server can use it. Products can't be deleted. A panel at the top shows the money made from orders, updating live, and the left column switches between products and the order history.

- **Editing a product** records a `ProductUpdated` event and affects carts straight away, but not a checkout that has started. If the product changed after you opened it, your save is rejected rather than overwriting that change. A SKU can't change.
- **Changing stock** receives or removes an amount, rather than setting a total, so it can't overwrite a sale. Stock that a checkout holds can't be removed.

### Languages

A product's name and description are translated, and responses follow the request's `Accept-Language`. `es-MX` falls back to `es`, and then to the default language, `en`, which every product must have. The admin page edits each language, and leaving a language empty removes its translation. Orders keep every translation as it was when they were placed.

### Logging

The domain and service layers don't log. Repositories and services publish events and errors on flows, `Dependencies.events` merges those into one stream, and `launchEventLogger` writes it to logback as JSON under the `io.dfox.commerce.EventLogger` logger: events at INFO, errors a caller caused at WARN, and background job failures at ERROR with their cause. This is separate from the event log in the UI, which only shows domain events. Ktor's own errors go to Ktor's logger.

---

## Architecture

### Layers

```
frontend (React)
    │  JSON over HTTP, Server-Sent Events
http      Routing.kt, Serialization.kt, main.kt
    │
api       Wire DTOs and domain-to-DTO mapping
service   CartService, CheckoutService, AdminService
    │
domain    Aggregates, events, errors and repository interfaces

infrastructure   In-memory repositories, periodic jobs
```

`domain` and `service` hold the application's logic, and don't schedule work, log or use any framework. Infrastructure depends on them and never the other way round. They do use coroutines, because their functions suspend, repository interfaces expose their events as a `SharedFlow`, and services publish their own events and errors on flows.

Routes call services and never touch repositories. Services return domain objects, and routes convert them to DTOs with `toApi`.

### Separate wire types

The `api` package has its own `Cart`, `CartItem`, `Product`, `AdminProduct`, `Checkout` and event types, separate from the domain ones. This lets the API differ from the domain model:

- A domain `CartItem` holds only a product ID, quantity and timestamp. The API version adds the SKU, name, description, unit price and line total, which are joined in at read time.
- A domain `Product` holds text in every language. The API version holds it in the one the client asked for, and only `AdminProduct` has them all, for editing.
- A domain `Product` knows nothing about stock. The API version adds `available`, and the separate `AdminProduct` adds its version and full stock levels, so the shop's `GET /products` doesn't expose them.
- The domain `ReservationStatus` is a sealed hierarchy. The API flattens it to one string, using the release reason as the status (`CANCELLED`, `EXPIRED` or `CART_CHANGED`).

### "Checkout" outside, "Reservation" inside

There is no `Checkout` domain type. The service and API call it a checkout, and the inventory domain calls the same thing a `Reservation`, because to inventory it's only a time-limited hold on stock. A checkout's ID is its reservation's ID. The reservation also carries the checkout's prices, which inventory never reads ([Prices are fixed when a checkout starts](#prices-are-fixed-when-a-checkout-starts)).

### Repository interfaces and implementations are separate

The interfaces are in `domain`, and the in-memory implementations are in `infrastructure`, with their locks, concurrent maps and publishing. Only `Dependencies` and tests refer to the implementations. The interfaces are written for a real database: they're `suspend`, and `InventoryRepository` documents that each stock-changing method "maps to one database transaction."

### Manual dependency injection

`Dependencies` is a plain class that builds the repositories and services, with no DI framework. Its constructor takes repositories as default arguments, so tests can substitute one, such as `InterleavingCartRepository`. It also seeds the data from `Fixtures`, which means the tests run against the same starting data as the real server.

### Background work is a service method on a timer

The work itself is an ordinary service method, `CartService.updateSnapshots` or `CheckoutService.expireReservations`. Each does one run, publishes what happened and returns it, so it can be tested by calling it, with no timer involved.

`PeriodicJob` in `infrastructure` provides only the timer. `Dependencies` builds one for each method, and `main` starts them with `launchIn` on the Ktor `Application`, so they stop with the server.

- They run on `Dispatchers.Default` with a default interval of 5 seconds.
- A run with nothing to do reports nothing.
- The service methods rethrow `CancellationException`, and report any other exception as a `ServiceFailure`. Continuing is safe because neither is needed for correct reads: snapshots only speed up reads, and expiry is also checked when a reservation is used.
- They're started in `main`, not in `configureRouting`, so HTTP tests don't run them. Those tests trigger the work directly and stay deterministic.

### How far CQRS goes

The separation of commands and queries is real but lightweight:

- **Commands** go through an aggregate that decides what happened, producing an event that's then saved.
- **Queries** read from the repositories and compose read models, such as cart plus product details or product plus availability.
- **Published events** are streamed to subscribers. The event log UI is effectively a client-side projection.

There's no separate read store: reads and writes share a repository.

---

## Domain model

There are five kinds of domain object, each handled differently according to what it needs. The reasons in this table are *(inferred)*.

| Concept | Style | Why |
|---|---|---|
| `Cart` | Event-sourced aggregate | Current state is derived entirely from its events. |
| `InventoryItem` | Current state plus a ledger, updated together | Every stock change must be auditable and also immediately readable. |
| `Reservation` | Immutable record, replaced in the store when its status changes | It's a process state rather than a history. Its stock effects are recorded on the inventory ledger. |
| `Order` | Immutable record, created by one event | It's what was bought, as it was at the time, so nothing should change it. |
| `Product` | Current state plus an event history, updated together | Changes need validating and need to be visible to anything that reacts to them, but nothing needs to rebuild a product by replaying. |

### Deciding is separate from applying

All three aggregates split a change into two steps:

- **Decide:** `Cart.addItem`, `InventoryItem.receive` and `Product.update` validate the request and return `Result<Event, Error>`. They don't change anything.
- **Apply:** `applyEvent` takes an event and returns a new immutable aggregate.

The aggregate's state therefore only ever changes through events, and replaying a log uses the same code as a live change. `testReplayingLedgerGivesCurrentState` checks this for inventory.

### Invalid objects are hard to construct

- `Cart`, `InventoryItem` and `Product` have private constructors, so they can only be created through their factories and events.
- `CartItem`'s factory is `internal`.
- `CartCreated` has a private primary constructor that fixes its sequence number at 0. `ProductCreated` does the same. `@ConsistentCopyVisibility` stops `copy` from getting around this, and `InventoryItem` and `Product` use the same annotation.
- `init` blocks enforce constructor invariants, including `reserved in 0..onHand` and a non-empty `Reservation` with no repeated product.

### Time is passed in

Domain methods take an `Instant` rather than reading the clock, so they stay pure and testable. `now()` in `service/Clock.kt` is the only place that reads the system clock, and services take it as an injected `clock`.

### Cart decisions

- **Adding an existing product produces `CartItemQuantityUpdated`.** `CartItemAdded` means a new line, and applying it to an existing line is treated as a bug.
- **Quantity events carry the resulting total, not a delta.** Each event states the line's quantity after the change.
- **A quantity of 0 is invalid.** Removing a line is its own operation and its own event, `CartItemRemoved`.
- **Overflow is checked by subtraction.** `quantity > MAX_QUANTITY - existingQuantity` can't overflow, unlike adding the two together. Inventory does the same with `Int.MAX_VALUE - onHand`.
- **Items keep the order they were added**, including when a quantity changes. The UI relies on this.
- **Checking out leaves the cart reusable.** `CartCheckedOut` empties the cart and keeps its identity and event history, so the same cart can check out again.
- **The cart knows nothing about checkouts.** The "can't change during checkout" rule lives in `CartService`, which coordinates the two aggregates.
- **The cart knows nothing about prices.** Its events hold no price, so unit prices, line totals and the total are worked out from the products' current prices each time it's read.

### Money

`Money` holds a `BigDecimal` amount in the currency's main unit, such as dollars, so arithmetic is exact and nothing can overflow, which means prices need no upper limit. It's always held to the currency's number of decimal places, because `BigDecimal` alone treats `19.9` and `19.90` as unequal. Under the [core error rule](#the-core-rule), each of its failures is a bug rather than something a caller can cause:

- A negative amount, a fraction of a cent, or adding a different currency throws.

Admins type prices, so an invalid one is a caller's mistake rather than a bug. `Money.of` therefore returns a `Result` with the first `ValidationError` it finds, which `Product` tags as the `price` field, and a request sends only an amount, so it can't introduce a second currency. The one limit is 30 digits before the decimal point. That isn't a limit on prices, which is about 10³⁰ dollars: it stops a short input such as `1e1000000000` from taking a huge amount of memory to make exact.

### Product decisions

- **Validation reports every problem at once**, so that a form can mark every wrong field. This is the same reasoning as a shortage listing every short line. Each rule is a function in the `validation` package, such as `maxLength` or `notBlank`, which returns a `Result` with a `ValidationError` describing what was wrong. `collect` runs several checks and keeps every error, and `forField` wraps an error in `FieldInvalid` to say which field it's about. A field inside another is wrapped at each level, so the Spanish name's error is under `translations`, then `es`, then `name`. `Product.create` and `update` take the text as it was given, keyed by language tag, just as they take a raw SKU and price, so one `collect` checks the SKU, every tag and text, and the price, and a request gets every problem at once. A check that reports several errors, such as the translations, is passed to `collect` as one `ValidationErrors`, which `collect` reports one by one.
- **The API sends each problem with its field and values**, such as `{"field":"translations.es.name","error":"MAX_LENGTH_EXCEEDED","expected":200,"actual":201}`, in an `INVALID_PRODUCT` error. The client owns the wording, as with every other error, so it can say exactly what's wrong, and mark the one field it's about. A regular expression isn't sent, since the client explains it for each field.
- **A SKU can't change.** It's an identifier, so `ProductUpdated` doesn't carry one, and uniqueness only has to be checked on creation.
- **Name and description are translated, and nothing else is.** `translations` is a map from language to text, with one store-wide default language, `en`, that every product must have. Keeping the map on the product means text and price change together, under one version check and one event history. The cost is that editing a translation can conflict with someone changing the price.
- **The domain has no current language.** Locales are `java.util.Locale`, and `textFor` takes the language ranges that a caller prefers and uses `Locale.lookup` to find the best match. A region falls back to its language, such as `es-MX` to `es`, and then to the default, so there's always text to show.
- **Events hold the resulting values rather than what changed**, as quantity events do. Comparing an event with the one before it shows what changed, including the old price.
- **Products can't be deleted.** See [Purpose and scope](#purpose-and-scope).

### Validation order

The order in which errors are reported is deliberate, and tests pin it:

1. A checkout in progress is reported before any other validation (`testCheckoutInProgressReportedBeforeOtherValidation`).
2. For a quantity update, a missing item is reported before an invalid quantity.
3. For an add, an invalid quantity is reported before an unknown product.
4. For a product update, invalid values are reported before a stale version, because reloading wouldn't fix them.

---

## Event sourcing and persistence

### Carts: the event log is the truth

`InMemoryCartRepository` stores an append-only list of events per cart. `findCart` rebuilds a cart by replaying events on top of the latest snapshot.

### Snapshots are an optimisation only

- Saving a cart doesn't touch its snapshot. A background job calls `updateSnapshots` every 5 seconds.
- The interface documents that `findCart` "is correct however far behind they are, but has more events to replay."
- **Read order matters:** `findCart` reads the snapshot first, then the events. Snapshots are built only from saved events, so the events read afterwards can never be behind the snapshot.
- **One bad cart doesn't stop the others.** `updateSnapshots` returns a `SnapshotUpdates` with a per-cart failure map, and the job publishes a `CartSnapshotFailed` for each failure.

### A save trusts the sequence number

`save` doesn't load the cart and replay the event against it. `Cart.checkEvent` checks only what it can without the cart (the quantity), and a matching sequence number is taken as evidence that the event came from a cart at the previous version. Saving therefore stays cheap. The cost is that a wrongly constructed event with a correct sequence number would be stored and only fail when replayed. Isolating snapshot failures per cart limits the damage from that *(inferred)*.

### Publishing happens at the repository

Each repository owns a `SharedFlow` of its events, and services simply expose it, as in `cartRepository.events`. This puts publishing in the one place that knows an event was really saved *(inferred)*. Tests confirm that only saved events are published.

### Event flow configuration

Every flow of events or errors comes from `eventFlow` in `service`, whether it carries a repository's events or a service's own events or errors:

```kotlin
MutableSharedFlow(
    replay = EVENT_REPLAY_SIZE,
    extraBufferCapacity = EVENT_BUFFER_SIZE,
    onBufferOverflow = BufferOverflow.DROP_OLDEST
)
```

- **`DROP_OLDEST`** means `tryEmit` never fails, and a slow subscriber misses events rather than holding up a save. Publishing favours write availability over complete delivery, and tests cover both slow and failing subscribers.
- **Replay of 5** gives a new subscriber some recent history.
- **A buffer of 1024** lets a subscriber fall behind during a burst without missing anything, which the log depends on. A checkout alone publishes one stock event per line, all at once.
- **Events are emitted outside the lock**, so subscribers never run while holding it.

The flow is a notification channel, so it isn't a reliable source of the full history. `findEvents` is.

### The event stream and logging

Application code doesn't log. Its state and actions are all published, so `Dependencies.events` merges every flow into one `Flow<Any>`, and `launchEventLogger` writes that stream to logback as JSON under the `io.dfox.commerce.EventLogger` logger. That's the only logging in the application's own code, although Ktor still logs for itself.

| Message | Published by | Level |
|---|---|---|
| Domain events | Repositories | INFO |
| `ServiceEvent`, on a service's `serviceEvents` flow | Services | INFO |
| `ServiceError` | Services, for every error they return | WARN |
| `ServiceFailure`, on a service's `errors` flow | Services | ERROR, with the cause |

The stream has no message type of its own, so the things on it don't need to know about it, and the logger chooses each level from the message's type. For example: `{"type":"StockReceived","productId":"…","sequenceNumber":1,"createdAt":"…","quantity":3}`.

The logger decides how messages become JSON, so the domain needs no serialization annotations:

- **It adds `type`**, the class name, because most messages don't say what they are.
- **An exception is its text.** A failure's stack trace goes to logback as usual, rather than into its JSON.
- **A `ReservationStatus` is its text**, because some statuses have no fields for JSON to show.
- **A message that can't be converted is logged as text**, so that it can't stop everything after it from being logged.

Each service publishes every error it returns on an `errors` flow, as well as returning it, so an error reaches the event stream whoever called the service. A service failure is a warning because a caller can cause it, and it has already been reported to that caller. A background failure has no caller to tell, so the log is the only place it appears.

This is separate from the event log in the UI. `/events` sends only domain events, because it's a view of the domain for clients, whereas the event stream is for operating the application. Anything else that needs to see everything can collect the event stream too, and it will get its own subscription.

### Revenue is a read model

`RevenueService` keeps the money made from orders, for the admin page. On starting, it adds up the orders in `OrderRepository`, and after that it adds each `OrderPlaced` from the same repository. A retried checkout saves no second order, so it can't add twice.

- **It subscribes before reading.** `onSubscription` reads the repository after the subscription exists, so an order during the read can't be missed.
- **Each order is counted once.** An order can be in both the read and the events, including those replayed to a new subscriber, so it remembers each order it has counted.
- **It listens to one flow rather than `Dependencies.events`.** A merged `Flow` can't say when it has subscribed, which the first point relies on.
- **Browsers get the whole total, not changes.** `GET /admin/revenue` sends the current total on connecting and each new one after that, through a `StateFlow`. A client that skips a value or reconnects is still correct.

The total can only be as complete as the events: a subscriber more than 1024 events behind would lose a sale until the next restart ([gaps](#known-gaps-and-open-questions)).

### Sequence numbers

| Stream | First sequence number | `version` |
|---|---|---|
| Cart | 0 (`CartCreated`) | Sequence number of the latest event |
| Inventory | 1 | Sequence number of the latest event, or 0 if none |
| Product | 0 (`ProductCreated`) | Sequence number of the latest event |

The difference follows from the models: carts and products have an explicit creation event, while an inventory item springs into existence the first time stock is received.

### Seed data

`Fixtures` holds 12 products and a stock level per SKU, and `Dependencies` saves them through the same events as any other product. The levels are chosen to exercise the UI's healthy, low-stock and out-of-stock cases, and a product with no entry (`OUT-4001`) is out of stock. Product IDs are random per JVM. The cart's ID is fixed, because the frontend hard-codes it.

---

## Concurrency

The two main repositories use different strategies because they protect different things. Products work the same way as carts.

| | Cart | Inventory |
|---|---|---|
| Strategy | Optimistic, per aggregate | Pessimistic, single global lock |
| Mechanism | `ConcurrentHashMap.compute`, version check on save | Coroutine `Mutex` guarding all state |
| Contention result | `CartVersionConflict`, mapped to 409 | Callers wait |
| Scope of atomicity | One event on one cart | A change across many products and reservations |

**Cart:** a cart is usually changed by one person, so conflicts should be rare. A conflict is reported to the caller and not retried, because the caller's decision was based on a state that no longer exists. Both reasons are *(inferred)*.

**Products:** a stale edit could silently undo someone else's price change, so `InMemoryProductRepository` checks the version inside `ConcurrentHashMap.compute`, and `ProductVersionConflict` becomes a 409. The caller sends the version it read, because the form may have been open for a while. A SKU is claimed with `putIfAbsent` in the same step, so only one of two racing creates can get it.

**Inventory:** a reservation must hold every line or none, across several products, and must never oversell. One mutex makes that simple to get right, and `testConcurrentReservationsNeverOversell` checks it. The cost is that all stock operations are serialized, which is fine in memory and maps to a transaction in a database.

**`Change` scope:** every inventory write runs through `change { … }`, which runs a block under the lock while collecting new events, then emits them after releasing it. Helpers that write state, such as `append` and `applyRelease`, are methods on the private `Change` inner class, so they can only be reached from inside a `change` block. The class's structure enforces the locking discipline for writes, though read helpers such as `findDueReservations` rely on their callers holding the lock.

**Copying the event list:** `findEvents` on the cart repository goes through a `Sequence`, because its single iterator sees a fixed view of the `CopyOnWriteArrayList`, whereas `List.drop` can re-read the list as it grows.

---

## Inventory and reservations

### Stock model

```
available = onHand − reserved
```

| Event | `onHand` | `reserved` |
|---|---|---|
| `StockReceived` | + quantity | |
| `StockRemoved` | − quantity | |
| `StockReserved` | | + quantity |
| `StockReleased` | | − quantity |
| `StockCommitted` | − quantity | − quantity |

### Admins change stock by an amount

An admin receives or removes a quantity rather than setting a total. Setting a total from a form that's been open for a while would overwrite any sale made in the meantime, whereas an amount can't lose one, and it's what the ledger records anyway.

Only available stock can be removed, so a checkout always gets what it holds. `remove` releases due reservations first, and asking for too much returns `InsufficientStock`. Removing stock that's in someone's cart is allowed because a cart holds nothing, and checkout then reports the shortage.

### Adding to a cart holds nothing

Stock is checked when adding to a cart, but only as advice: two carts can both add the last unit, and checkout makes the final decision. A cart item isn't a claim on stock, so abandoned carts can't lock inventory. The cost is that a shopper can learn at checkout that an item has sold out.

The check only applies to increases. A decrease is always allowed, even if the cart holds more than is now available, so a shopper can always fix an oversubscribed cart. Unknown products are also only rejected as part of this check.

### Reservations are all-or-nothing

`reserve` holds stock for every line or for none. If lines are short, `InsufficientStock` lists **every** short line rather than the first, so the shopper can fix them all at once. A cart can have only one open reservation, tracked by `openReservationIdsByCart`.

### Expiry is logical first and physical later

A reservation expires at `expiresAt`, 10 minutes after it starts. No timer has to fire for that to take effect, because expiry is enforced in several places:

| Where | Effect |
|---|---|
| `findAvailability` | Counts due reservations' stock as available **without changing anything** |
| `findActiveReservation` | Treats an expired reservation as absent, so the cart can change immediately |
| `reserve` | Releases due reservations first, so their stock and carts are free |
| `remove` | Releases due reservations first, so their stock can be removed |
| `findStock` | Counts due reservations' stock as available **without changing anything**, as `findAvailability` does |
| `beginCompletion` | Refuses and releases an expired reservation |
| Background sweep | Releases due reservations within 5 seconds, which writes the ledger events |

This means correctness never depends on the sweep. Its job is to make the ledger catch up.

`findAvailability` stays a pure read, so a query never has to write. `Completing` reservations are never treated as expired, because `isExpiredAt` is only true for `Active`.

### Reservation state machine

```
             beginCompletion                commit
  Active ───────────────────▶ Completing ───────────▶ Committed
    │                             │
    │ cancel, or expiry           │ cart changed
    ▼                             ▼
  Released(CANCELLED | EXPIRED)   Released(CART_CHANGED)
```

| Status | `beginCompletion` | `commit` | `release` | Sweep |
|---|---|---|---|---|
| `Active`, not due | → `Completing` | Throws (bug) | → `Released(reason)` | No change |
| `Active`, due | → `Released(EXPIRED)`, returns `ReservationClosed` | Throws (bug) | → `Released(reason)` | → `Released(EXPIRED)` |
| `Completing` | `ReservationInProgress` | → `Committed` | `CART_CHANGED` allowed, otherwise `ReservationInProgress` | No change |
| `Committed` | `ReservationClosed` | No-op, success | `ReservationClosed` | No change |
| `Released` | `ReservationClosed` | `ReservationClosed` | No-op, keeps original reason | No change |

**`Completing` exists** so that a reservation can't expire or be cancelled while payment and the cart update are happening. `CART_CHANGED` is the one permitted release, because it's the one failure that can occur during completion.

**Releasing is idempotent and keeps the first reason.** A checkout that expired and is then cancelled still reports `EXPIRED`.

**Stock history and reservation status are recorded differently.** Stock changes are on the ledger, and reservation status is stored as a plain field. `Completing` has no event, because it doesn't change stock.

---

## Checkout

`CheckoutService` coordinates three repositories and acts as a small process manager. Cart and inventory are separate aggregates with no shared transaction, so the flow relies on ordering, version checks and compensation.

### Starting

1. Find the cart, or return 404.
2. If the cart already has an active checkout, return it. Repeating a start is safe, including while another request is completing.
3. Reject an empty cart.
4. Build a reservation that records the **cart version** it was made from and each product's **current price**, then reserve.

If another request reserved after step 2, `ActiveReservationExists` carries the winner and is returned as a success, so concurrent starts converge on one checkout.

### Prices are fixed when a checkout starts

The cart always shows current prices, and starting a checkout copies them onto the reservation's lines as `unitPrice`. From then on the shopper pays those prices, even if a product's price changes, and the API reads a checkout's prices from its lines rather than from the product. `Reservation.total` is the amount that payment would charge, and completing the checkout copies the prices onto an order.

The prices are on the reservation rather than in a separate store because it's one write. A separate store would need a second write with no shared transaction, so a checkout could exist without prices. Keeping them together also means that concurrent starts and repeated completes need no extra code to agree on prices. The cost is that an inventory type holds a field that inventory doesn't use.

### Completing

```
findReservation
  └─ NonCancellable:
       beginCompletion            Active → Completing (expiry can no longer take it)
       [payment would go here]
       save CartCheckedOut        at reservation.cartVersion + 1
         ├─ ok        → save OrderPlaced, the record of the sale
         │              commit    Completing → Committed, stock sold
         └─ conflict  → release   Released(CART_CHANGED), stock returned, 409
```

The order is deliberate: "so that a failure can't lose a sale or strand stock."

**An order is only placed once a sale can't conflict.** It's saved after the cart, so a cart that changed places no order, and before the commit. Its ID is the checkout's, and only one request gets past `beginCompletion`, so retrying can't place a second one. It copies each product's SKU and every translation, because looking them up later would let a rename rewrite past sales, and keeping them all means that it can be shown in any language afterwards. A product that's gone can't lose the sale at this point, so the line keeps what it can.

**The cart version closes the race between the two aggregates.** `CartService` checks for an active checkout and then saves, and these aren't atomic, so a cart change can slip in just after a checkout starts. Rather than try to prevent that, the design detects it: `CartCheckedOut` is built directly at `cartVersion + 1`, so any intervening change makes the save fail. The shopper is never sold something different from what the reservation holds. `testCompleteReleasesStockWhenCartChanged` and the HTTP-level equivalent cover this.

**`NonCancellable` makes completion finish.** If the caller disconnects partway through, stopping "would leave the reservation completing forever, holding its stock and blocking its cart." `testCompleteFinishesEvenIfTheCallerIsCancelled` covers this.

**Failures after `beginCompletion` that shouldn't occur use `unwrap`.** After a successful cart save, a failing `commit` is a bug rather than a business outcome, so it throws.

### Idempotency

| Repeated call | Result |
|---|---|
| `start` with an active checkout | Returns the same checkout |
| `complete` after success | Returns the same result, with no changes |
| `cancel` after cancel or expiry | Returns its status, with no changes |
| `complete` or `cancel` while completing | 409 `CheckoutInProgress` |
| `complete` after a release, or `cancel` after commit | 409 `CheckoutClosed` |

Retry safety matters here because the caller of a completion can lose the response without knowing whether it succeeded *(inferred)*.

---

## Error handling

### The core rule

Recoverable failures are error classes returned through `Result`, and exceptions are only for unrecoverable failures that indicate a bug. This is a rule stated by the project's author, and exceptions in `applyEvent` and `init` blocks are expected to stay as exceptions.

| Failure | Mechanism | Example |
|---|---|---|
| Anything a caller can cause or handle | `Result` error class | `InvalidQuantity`, `CartVersionConflict`, `InsufficientStock` |
| Corrupted state or a broken invariant | Exception | Bad sequence number in `applyEvent`, `reserved > onHand` |
| Internal misuse | Exception | Reserving a non-new reservation, committing without `beginCompletion` |

Results use `kotlin-result` (`com.michael-bull.kotlin-result`). The compiler flag `-Xreturn-value-checker=full` reports ignored return values, so a `Result` can't be dropped by accident, and a deliberate discard has to be written as `val _ = …`.

### Each layer has its own error types

Errors are sealed hierarchies, so every `when` is exhaustive and a new error forces each mapping to be updated.

```
Domain:   CartError ◀── CartRepositoryError      InventoryError
                │                                     │
Service:  CartServiceError                   CheckoutServiceError
                │                                     │
HTTP:     status code + ApiError
```

- Names repeat between layers (`CartNotFound`, `InvalidQuantity`, `InsufficientStock`), so services import the domain versions under aliases such as `RepositoryCartNotFound`.
- Service errors add what the domain doesn't know. `ProductShortage` adds a product's translations to the domain's `StockShortage`, and the HTTP layer picks the language, so services stay free of it and the message can name the product.
- Each service's errors are nested in its own sealed interface, as with `ApiError`. An error that more than one service can return, such as `CartNotFound`, has a separate class in each hierarchy, so `CartServiceError.CartNotFound` and `CheckoutServiceError.CartNotFound` aren't equal. Each hierarchy can then change without affecting the others.
- All three services' hierarchies extend `ServiceError`, and each service publishes the errors it returns on an `errors` flow, for the event stream.
- Background work has no caller to explain an error to, so a failure is a `ServiceFailure` holding the exception. These are also part of their service's error hierarchy, such as `CheckoutServiceError.ReservationExpiryFailed`, so they're published on its `errors` flow. Routes treat receiving one as a bug, and the logger checks for `ServiceFailure` first so that it stays an ERROR with its cause.
- Mappings throw for impossible cases, such as `CartAlreadyExists` when changing an existing cart. The type system allows those cases, but reaching one indicates a bug.

---

## HTTP API and event stream

### Routes

| Method and path | Purpose |
|---|---|
| `GET /products` | All products sorted by name in the language asked for, with availability |
| `GET /cart/{id}` | The cart with product details |
| `POST /cart/{id}/items` | Add a product, summing with any existing quantity |
| `PATCH /cart/{id}/items/{productId}` | Set an absolute quantity |
| `DELETE /cart/{id}/items/{productId}` | Remove a line. Repeating it returns 404. |
| `POST /cart/{id}/checkout` | Start a checkout, or return the active one |
| `GET /cart/{id}/checkout` | The active checkout, or 404 |
| `POST /checkout/{id}/complete` | Complete. Safe to retry. |
| `POST /checkout/{id}/cancel` | Cancel. Safe to retry. |
| `GET /events` | SSE stream of cart, stock, product and order events |
| `GET /admin/revenue` | SSE stream of the money made from orders |
| `GET /admin/orders` | All orders, newest first |
| `GET /admin/products` | All products with their versions and stock levels |
| `POST /admin/products` | Create a product, with no stock. Returns 201. |
| `PUT /admin/products/{id}` | Change a product's name, description and price, sending the version that was read |
| `POST /admin/products/{id}/stock/receive` | Add stock |
| `POST /admin/products/{id}/stock/remove` | Remove stock that isn't reserved |
| `GET /` | The shop, from static resources |
| `GET /admin` | The admin page, from static resources |

Checkout actions are `POST` sub-resources such as `/complete` and `/cancel`, because they're commands rather than state replacements *(inferred)*. Mutations return the full updated cart or checkout.

### Status codes

| Status | Meaning | Body |
|---|---|---|
| 400 | Invalid quantity, quantity or stock over the limit, invalid product, malformed ID or body | `ApiError`, except for a malformed ID or body |
| 404 | Unknown cart, checkout, product or cart item | Empty |
| 409 | Valid request that conflicts with current state: cart or product changed, insufficient stock, checkout in progress or closed, empty cart, duplicate SKU | `ApiError` |

`ApiError` is JSON with a stable `code` and the values a message needs, such as `{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"…","name":"Dutch Oven","available":2}]}`. The client owns the wording, so all translations live in one place. `frontend/src/apiError.ts` mirrors the type and turns it into a message, joining every shortage together. Any other failure shows the client's fallback message with the HTTP status.

### Language

Product text in a response follows the request's `Accept-Language`, which `Locale.LanguageRange.parse` reads with its weights. A header that can't be read is treated as asking for nothing, so it gets the default language rather than an error. The API mapping layer resolves it, so services and the domain never see a current language, and `sortedByName` sorts for that language in the same place. The `/events` stream uses the default language, because it's diagnostic and browsers can't set headers on an `EventSource`.

A translation's language tag is checked by `languageTag` in the `validation` package, which reads it strictly with `Locale.Builder`. `Locale.forLanguageTag` would quietly drop what it can't read, turning `es-MX-!!` into `es-MX`. `ProductTranslations.parse` reads every tag this way when a product is created or updated, so a tag that isn't well formed is one of the product's problems, reported with the rest under the tag as it was sent, such as `translations.es-MX-!!`. Its text is still checked, so both can be fixed at once. `und` is well formed but has no language, so `ProductTranslations` rejects it. Tags are written in their standard case, such as `es-MX`, in responses and in the logs.

### Serialization

The API uses Jackson rather than `kotlinx.serialization`. `kotlin.uuid.Uuid` and `kotlin.time.Instant` are registered as string types through `commerceJacksonModule`, and a shared `commerceObjectMapper` is also used for SSE payloads, so both channels produce the same format.

Money is sent as `{"amount":"30.00","currency":"USD"}`, with the amount as a decimal string in the currency's main unit. It's a string because a browser holds a JSON number as a float, which loses precision above about 9 × 10¹⁵. An empty cart's `total` is `null`, because it has no items to take a currency from. A request's `price` can be a string or a number, and either is read exactly.

A number with a fraction is rejected for an integer field such as a quantity, through `ACCEPT_FLOAT_AS_INT`. Jackson would otherwise read `1.5` as 1.

### Server-Sent Events

SSE fits because the data only flows from server to client, and it works over plain HTTP with browser-managed reconnection *(inferred)*.

- **Merged streams:** cart, inventory, product and order flows are merged into one endpoint, so a client gets one view of the system. The merge doesn't guarantee an order across the two flows, which is why the client sorts events itself.
- **One kind of message:** every event is a default SSE message, with its type in the data. A client therefore gets every event without listing their names, including ones it doesn't know about yet.
- **A typed payload:** `api.Event` is a sealed class with one case per domain event, holding only that event's fields. It follows the same pattern as `ApiError`: a stable `type` and the values needed, with the client owning how they're shown. The JSON is flat, such as `{"type":"StockReleased","productId":"…","sequenceNumber":2,"createdAt":"…","quantity":3,"reservationId":"…","reason":"EXPIRED"}`. A new domain event fails the exhaustive `when` in `toApi`, so it can't be left out by accident.
- **Stable IDs:** `{cartId}:{seq}`, `inventory:{productId}:{seq}`, `product:{productId}:{seq}` and `order:{orderId}:{seq}`. The prefixes stop the streams from colliding, and the client uses these IDs to discard duplicates.
- **Heartbeat:** a comment is sent every 15 seconds, to keep idle connections alive *(inferred)*.
- **No `Last-Event-ID` resume:** a reconnecting client gets the most recent replay from each flow and removes duplicates. Events beyond that window are missed, which suits a diagnostic log *(inferred)*.

---

## Frontend

### Stack

React 19 with TypeScript in strict mode, bundled by esbuild, with plain CSS. There's no router, state library, or data-fetching library. `useState`, `useEffect` and `fetch` cover two simple pages, which are separate bundles and navigate with plain links.

### The server is the source of truth

The client holds a copy of server state and never predicts changes:

- **Every action reloads.** `runAction` runs the action and then reloads the cart and checkout, and also bumps `productsVersion` to reload products. It does this **whether or not the action worked**, because a failure usually means the page was out of date, for example if the checkout expired or stock ran out.
- **Mutation responses are ignored.** One reload path keeps the logic simple, at the cost of extra requests.
- **The server does all the money arithmetic.** It sends every line total and total, and `formatMoney` only displays them. The one exception is `parseMoneyInput`, which turns a typed price into a decimal string using its digits, so any amount stays exact. `formatMoney` passes that string straight to `Intl.NumberFormat`, which formats it without converting it to a float.
- **Business rules are mostly left to the server.** The UI disables what it knows won't work, but the server decides. The expiry timer is the clearest example: when it reaches zero, the client asks the server, because "clocks can differ." It only tells the shopper the checkout expired if the server agrees.

### State shapes

Loading state is a discriminated union (`loading`, `error` or `loaded`), so invalid combinations can't be represented. Effects use `AbortController` to cancel in-flight requests when they re-run or unmount.

### Errors

`ErrorBands` shows each failed action and failed load in its own band, in a stack fixed to the top of the window, with the newest first. Each band disappears after 10 seconds or when dismissed, and starting another action doesn't clear them. A repeated message replaces the band showing it and restarts its timer, rather than piling up copies. The stack is limited to half of the window and scrolls beyond that. It covers what's beneath it rather than pushing it down, so controls don't move under the pointer when bands come and go. A section that failed to load also keeps its message in place, because it would otherwise be blank once the band has gone. Notices such as an order being placed aren't errors, so they stay in the cart section.

### Admin page

The page at `/admin` has a table of products with their stock on the left, and a panel on the right for creating or editing one. Above that panel, `RevenuePanel` shows the total money made, updating live over its own `EventSource`. The left column switches between products and the order history, and each new total reloads the orders, so a sale from the shop appears without another connection.

- **The form shows one language at a time**, to leave room for the rest of the panel. Buttons pick the language and mark any with no translation. A failed save moves to a language with the problem and flags it on its button, so a mistake can't be hidden in a language that isn't showing.
- **Each form remembers the version it was filled from.** Reloading the list doesn't change it, so saving can't overwrite a change made since. When the list shows a newer version, the form says so and offers to load the latest values, without discarding what's been typed.
- **Rejected fields are marked with `aria-invalid`.** `InvalidProductError` keeps the server's problems as well as the message, and each problem's field path says which input to mark, and which language to switch to. Changing a field clears its mark. The price parser reports through the same error, as `NOT_AN_AMOUNT`.
- **Prices accept either decimal separator and no group separators**, because `1,000` could mean 1 or 1000.
- **Stock is reloaded after your own actions**, as in the shop, so reserved counts can lag. That's safe because the server decides what can be removed.

### Event log

- Events are placed by `createdAt` and then sequence number, not by arrival, because replay and concurrent saves can deliver them out of order.
- Duplicates from reconnect replay are removed by event ID.
- The log is capped at 500 events.
- Connection status (Live, Connecting…, Disconnected) comes from `EventSource`'s own state.
- The log only displays events. It doesn't drive updates to the cart or product list.
- **Each event type is formatted by its own case.** `LogEvent` is a union on `type` that mirrors `api.Event`, and `EventDetails` switches on it to show labelled fields such as `Quantity: 3`, so a new event type is a compile error until it has a case. An event from a newer server has no case at runtime, so it shows as raw JSON rather than being lost.

### Internationalization

Text uses `i18next` with `react-i18next`, and messages are bundled from `frontend/src/locales`. The languages are English and Spanish. To add one, add its file and list it in `LANGUAGES` and the resources in `i18n.ts`.

- **Translations are type-checked.** `i18next.d.ts` derives the keys from `en.json`, so a key that doesn't exist fails `tsc`, and so does a language that's missing one. Plural forms that English doesn't have, such as Spanish `_many`, aren't checked.
- **The language comes from the switcher in the page header**, which remembers the choice in `localStorage`. Until a language is chosen it comes from the browser. Text without a translation falls back to English, while dates and times still follow the browser's locale.
- **Each page sets its own title**, which follows the language.
- **Errors and notices are translated when they appear**, so one already on screen keeps its language until the next action.
- **Prices follow the chosen language**, through `Intl.NumberFormat`, so the same price shows as `$45.00` or `45,00 US$`. The currency itself doesn't change.
- **Product text comes from the server in the chosen language.** `apiFetch` sends the language as `Accept-Language` with every request, and a page refetches when the language changes. A product without that translation shows the default language's text.
- **Event type names aren't translated**, because they're diagnostic identifiers. The event log's headings, connection status and details are, including field names, release reasons and prices. Text that comes from the server, such as a product's name, isn't.

### Accessibility

Accessibility is treated as a design requirement, and several decisions exist only for it:

- **`ActionButton` uses `aria-disabled`, not `disabled`.** A disabled button loses keyboard focus, which would send the user back to the top of the page each time it was briefly disabled during a request.
- **Focus moves on removal.** Removing a line destroys the focused button, so focus moves to the item that replaced it, then the last item, then the empty-cart message. Dismissing an error band moves focus to the next band, and dismissing the last one returns focus to where it was outside the bands.
- **Live regions:** errors use `role="alert"`, notices and connection status use `role="status"`, and the event log uses `role="log"`.
- **Labels:** icon-like buttons have specific labels such as "Decrease quantity of …", and the actions column has a visually hidden header.

### Display decisions

- **The product list shows what's in the cart beside what's available.** Adding to a cart reserves nothing, so `available` doesn't change until a checkout starts. Subtracting the cart's quantity would count it twice during a checkout, when that stock is already reserved, and would misstate stock that other carts can still buy. The add button and the cart's increase button are disabled once the cart holds everything available, although the server still decides. `App` loads the products through `useProducts`, so the list and the cart read the same availability.
- **The cart is shown newest first** by reversing server order. `updatedAt` isn't used, "because rows would jump to the top whenever a quantity changed."
- **The minus button is disabled at quantity 1**, because the server rejects 0. Remove handles the last unit.
- **The checkout panel is keyed by checkout ID**, so a new checkout gets fresh timer state.
- **Only one total shows at a time.** The checkout panel's fixed total replaces the cart's total during a checkout, and the cart's rows show the prices that checkout fixed, so they always add up to it.
- **Stock and cart controls are locked** while any request runs or a checkout is active.

### Layout and theming

- On large windows (at least `64rem` wide and `40rem` tall) the page fills the viewport, the lists scroll individually, and the event log has a fixed height of a header plus 5 rows. Smaller windows fall back to a normal scrolling page.
- The cart column is never narrower than its content, so nothing in it gets cut off.
- `color-scheme: light dark`, the `Canvas` system color and `currentColor`-based borders provide dark mode without a separate theme.

---

## Testing

No mocking library is used. Tests run against real in-memory implementations.

| Level | Files | Focus |
|---|---|---|
| Domain | `CartTest`, `InventoryItemTest`, `ProductTest`, `OrderTest`, `MoneyTest` | Decisions, event application, invariants |
| Repository | `InMemoryCartRepositoryTest`, `InMemoryInventoryRepositoryTest`, `InMemoryProductRepositoryTest`, `InMemoryOrderRepositoryTest` | Conflicts, concurrency, snapshots, publishing, atomicity |
| Service | `CartServiceTest`, `CheckoutServiceTest`, `AdminServiceTest` | Coordination, ordering, idempotency, cancellation |
| Background work | `BackgroundWorkTest`, `PeriodicJobTest` | What a run returns and publishes, cancellation, repeating until cancelled |
| Event stream | `EventsTest`, `EventLoggerTest`, `ServiceErrorsTest` | Every source reaching the stream, no loss in a burst, log levels |
| HTTP | `ServerTest` | Status codes, messages, SSE, the seeded app, static assets |

**Races are tested deterministically.** `InterleavingCartRepository` wraps the real repository using Kotlin delegation and runs an action just before the next save, "as if another writer got in after the caller's read." This reproduces a specific interleaving on every run, instead of hoping a stress test hits it. Stress tests cover the cases where the property matters more than the specific order, such as never overselling.

**Time is injected.** All three services take a `clock`, and the inventory repository takes `at` arguments, so expiry tests don't have to wait.

The frontend has no automated tests beyond `ServerTest` checking that the app and its assets are served.

---

---

## Known gaps and open questions

These came up while writing the design notes in this document. They're from reading the code: none has been reproduced by running the application. They're listed for review, and some may be acceptable for an example project.

### Would matter once real payment or persistence is added

1. **Payment comes before the check that can fail.** The placeholder for payment sits before the `CartCheckedOut` save, so a cart-version conflict would happen after the shopper has paid and would need a refund path. Alternatively, payment could move after a step that can no longer conflict.
2. **A `Completing` reservation can get stuck.** `NonCancellable` handles caller cancellation only. An exception or a process crash between `beginCompletion` and `commit` would leave the reservation `Completing` forever, because nothing sweeps that state. Retrying `complete` returns `CheckoutInProgress`, so a retry can't recover it either. This can't outlive a restart today because everything is in memory, but it could with a database.
3. **Cart save, order save and commit aren't atomic.** A crash between them could empty the cart with no order, or leave an order whose stock is still held. This is the same recovery problem as item 2.
4. **The inventory lock is global.** All stock operations across all products are serialized, and availability checks scan every open reservation. This is fine for an example, but a database implementation should use narrower locking.

### Behaviour worth confirming

5. **Cancelling after the expiry time but before the sweep records `CANCELLED`, not `EXPIRED`.** `release` doesn't check `isExpiredAt`. `testCancelAfterExpiryKeepsTheExpiredStatus` only covers a cancel after the sweep has run. The stock outcome is the same either way.
6. **The frontend can stop checking for expiry when its clock is ahead of the server's.** The effect in `CheckoutPanel` runs only when `expired` changes. If the first check finds the checkout still active, the timer stays at 0:00 and nothing checks again until the user acts.
7. **The UI doesn't react to other clients' changes.** The cart and availability only refresh after the user's own actions or on page load, even though the SSE stream carries the information needed. This also means stock can look stale.
8. **`GET /cart/{id}/checkout` returns 404 for both an unknown cart and a cart with no checkout**, so a client can't tell them apart. The frontend treats both as no checkout.

### Inconsistencies

9. **A client can receive up to 15 replayed events on connect**, 5 from each of the three domain flows, in no particular order across them.
10. **`api.Event` and `LogEvent` are kept in step by hand.** Each side's compiler catches a missing case on its own side, but nothing checks that the two match, so a field renamed on the server would still compile on the client. The same is true of `ApiError` and `apiError.ts`.

### Apparently unused configuration

11. **`kotlin("plugin.serialization")` and the KSP plugin** are applied in `build.gradle.kts`, but nothing in `src/main/kotlin` or the build uses `kotlinx.serialization` or declares a KSP processor. The serialization plugin is also pinned to 2.0.21, while Kotlin is 2.4.20.
12. **`application.yaml` sets port 8080**, but `main` uses `embeddedServer(Netty, port = 8080)` directly, and no code in `src/main/kotlin` reads the configuration file.
13. **The `kotlin-multiplatform` plugin alias** in `libs.versions.toml` isn't applied.

### Follow from the admin page

14. **`/admin` has no authentication.** Anyone who can reach the server can change prices and stock, and it listens on all interfaces. This is accepted for a demonstration. `adminRoutes` keeps every such route in one place for when that changes.
15. **Deleting a product would break carts that hold it.** `GET /cart/{id}` and starting a checkout both treat a missing product as a bug and throw, so the request fails with a 500. Nothing can delete a product, so this can't happen today, but adding deletion would need a recoverable path or a way to retire products.
16. **Saving without changing anything still records a `ProductUpdated`**, which a future subscriber would need to allow for.
17. **The two pages each bundle their own copy of React**, because esbuild's code splitting isn't enabled. That keeps the build simple, at the cost of about 300 KB per page.

### Limits of the event stream

18. **Failures outside the services aren't on the event stream, by design.** The stream covers the application's own state and actions, so Ktor's errors stay with Ktor's logger. A malformed ID or body gets its 400 before any service runs, and nothing is logged for it. An unexpected exception, which indicates a bug, is logged by Ktor.
19. **Most seed data isn't logged.** `Dependencies` seeds its data before anything can collect the event stream, so the logger only gets the replay of the last 5 events from each flow at startup.
20. **The event stream has no overall order.** Each flow stays in order, but merging them means that events from different flows can appear in either order, such as a product's `StockReceived` before its `ProductCreated`. Each event's `createdAt` shows when it happened, and the log's own timestamp doesn't.
21. **The log can still miss events.** A subscriber that falls more than 1024 events behind a flow loses the oldest, because publishing never waits for it. The log could also lose whatever is still buffered when the process stops.
