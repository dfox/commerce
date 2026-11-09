# Commerce Example

An e-commerce application which demonstrates DDD and CQRS concepts.

It's an example application, and that explains much of what it does and doesn't include. Most of the reasoning below comes from the code comments and the tests. Where nothing records why a choice was made, the reasoning is marked *(inferred)*: it's a reading of the code rather than a stated intent, so treat it as a question to check. [Known gaps and open questions](#known-gaps-and-open-questions) lists gaps and inconsistencies found while writing this.

## Contents

1. [Purpose and scope](#purpose-and-scope)
2. [Building and running](#building-and-running)
3. [Features](#features)
4. [Architecture](#architecture)
5. [Lifecycle of a shopping session](#lifecycle-of-a-shopping-session)
6. [Domain model](#domain-model)
7. [Event sourcing and persistence](#event-sourcing-and-persistence)
8. [Concurrency](#concurrency)
9. [Inventory and reservations](#inventory-and-reservations)
10. [Checkout](#checkout)
11. [Error handling](#error-handling)
12. [HTTP API and event stream](#http-api-and-event-stream)
13. [Frontend](#frontend)
14. [Testing](#testing)
15. [Known gaps and open questions](#known-gaps-and-open-questions)

---

## Purpose and scope

This application is designed to demonstrate multiple programming concepts in a concrete, and easily understood way. The codebase is relatively small. There are no infrastructure dependencies like databases or message busses. Rather, there are a number of simple, in memory implementations of the various components which allow the developer to see how a production-ready version could be implemented. 

### Domain Driven Design

The application follows Domain Driven Design principles. Aggregates, entities and value objects hold the data and implement the business logic. A service layer provides the main API and sequences the necessary side effects such as loading entities, saving events, and other tasks. Importantly, the core contains no dependencies on any infrastructure. All access to things like databases and message busses are done via interfaces in the language of the domain. This allows the core to easily gain 100% test coverage. When infrastructure is added, it goes in its own package, `infrastructure`, which depends on the core and never the other way round.

### Always valid objects aka parse don't validate

None of the domain objects in the application can be created in an invalid state, or made invalid by calling any of their methods. This drastically simplifies code throughout the application because functions can assume that if they are provided an object, the invariants of that object are held. 

To help make this easier, there is a small library of validation functions which validate simple values. For more complex objects, a collector can compose them into an easily readable set. Field errors are marked with the field being validated so they can be surfaced to the API layer.

An example of a small value object is `Sku`. A `Sku` has a string value which must match a regular expression pattern. Code must provide a valid string value to create a `Sku`. It cannot be created any other way. Other parts of the application do not need to be aware of what the `Sku` format is, but can assume that if an instance of `Sku` exists, it is valid.

```kotlin
@JvmInline
value class Sku private constructor(val value: String) {
    override fun toString() = value

    companion object {
        const val MAX_LENGTH = 64

        private val FORMAT = Regex("\\S+")

        fun of(value: String): Result<Sku, ValidationError> =
            maxLength(value, MAX_LENGTH)
                .andThen { matches(value, FORMAT) }
                .map(::Sku)
    }
}
```

An example of a more complex object is `Product` which has a `create` method:

```kotlin
fun create(
    id: ProductId,
    sku: String,
    texts: Map<String, ProductTextInput>,
    price: BigDecimal,
    createdAt: Instant
): Result<ProductCreated, List<ValidationError>> =
    collect(
        field(Product::sku, Sku.of(sku)),
        field(Product::translations, ProductTranslations.parse(texts).asOneError()),
        field(Product::price, Money.of(price, USD))
    ) { validSku, translations, money ->
        ProductCreated(id, createdAt, validSku, translations, money)
    }
```

The `collect()` function merges `Result`s using a collector. If any of the results are `Err`, their error values are aggregated into a `List<ValidationError>` and returned. Otherwise, the collector returns the valid instance. The `field()` function can take a `KProperty` to use as the field name. This reduces magic strings and also allows refactoring of the field names. 

### Event driven

The application is event-driven. Entities are immutable in this application. Wherever possible, immutable data structures are used throughout. When entities are changed, they do not immediately return a new version of themselves. Instead, they return an event which describes the change which occurred. That event can be applied to the entity to calculate its new state. The advantage of such a design is that every change is recorded as it happened. A cart's state is calculated completely from the history of its changes, and the other objects record their changes as events alongside their current state. This has a profound effect on the architecture and allows for very sophisticated features which are difficult to achieve with structural models. 

**Deliberately or currently absent:**

| Absent | How the application behaves instead |
|---|---|
| Real payment | `FakePaymentProcessor` stands in for a card processor, deciding each payment from a test card's token. No money moves. |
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

The React app lives in `frontend/`, with the shop and the admin page as separate bundles. Gradle downloads Node, builds the app and packages it into the server's resources, so they're served at http://localhost:8080/ and http://localhost:8080/admin.

Gradle owns the whole build, so there's no separate frontend step:

- The `node-gradle` plugin downloads a pinned Node version, so developers don't need Node installed.
- `buildFrontend` runs `tsc --noEmit` followed by esbuild, which builds the shop and the admin page as separate bundles, with declared inputs and outputs so Gradle can skip it when nothing changed.
- The frontend tasks belong to `commerce-http`, whose routes serve the app. Its `processResources` copies the output into `static`, and Ktor serves it from the classpath.
- `testFrontend` runs the frontend's tests as part of `commerce-http`'s `test`.
- The Node repository is declared in `settings.gradle.kts`, with `distBaseUrl = null`, because a repository added by the plugin at project level would take precedence over those in settings.

Serving the frontend from the backend means the same origin in development and production, so no CORS or proxy configuration is needed.

### Working on the frontend

To work on the frontend, run `./gradlew run` in one terminal and `./gradlew -t :commerce-http:processResources` in another. Gradle rebuilds the app whenever a frontend file changes, without restarting the server, and you refresh the browser to see the result. That works because `run` puts `commerce-http`'s resources directory ahead of its jar on the classpath.

There's no dev server or proxy, so the trade-off is no hot reloading in exchange for fewer tools and a single development path *(inferred)*.

---

## Features

An overview of what the application does. The sections after this explain how and why.

### Inventory and checkout

Every stock change is recorded in a ledger of `StockReceived`, `StockReserved`, `StockReleased` and `StockCommitted` events. A product's available stock is what's on hand minus what's reserved.

A purchase goes through adding to a cart, starting a checkout that reserves stock for 10 minutes, and paying or letting it go. [Lifecycle of a shopping session](#lifecycle-of-a-shopping-session) follows each step.

### Pricing

Every product has a price in USD. The cart always shows current prices, and starting a checkout fixes the prices for as long as that checkout lasts, so a later price change doesn't affect what the shopper pays. Money is sent as a decimal string in dollars, such as `{"amount":"30.00","currency":"USD"}`, and the client formats it for the chosen language. Prices have no upper limit.

### Admin

The admin page at http://localhost:8080/admin creates and edits products and changes stock. It has no authentication, so anyone who can reach the server can use it. Products can't be deleted. A panel at the top shows the money made from orders, updating live, and the left column switches between products and the order history.

- **Editing a product** records a `ProductUpdated` event and affects carts straight away, but not a checkout that has started. If the product changed after you opened it, your save is rejected rather than overwriting that change. A SKU can't change.
- **Changing stock** receives or removes an amount, rather than setting a total, so it can't overwrite a sale. Stock that a checkout holds can't be removed.

### Languages

A product's name and description are translated, and responses follow the request's `Accept-Language`. `es-MX` falls back to `es`, and then to the default language, `en`, which every product must have. The admin page edits each language, and leaving a language empty removes its translation. Each translation needs both a name and a description. Orders keep every translation as it was when they were placed.

### Logging

The domain and service layers don't log. Repositories and services publish events and errors on flows, `Dependencies.events` merges those into one stream, and `launchEventLogger` writes it to logback as JSON under the `io.dfox.commerce.EventLogger` logger: events at INFO, errors a caller caused at WARN, and background job failures at ERROR with their cause. This is separate from the event log in the UI, which only shows domain events. Ktor's own errors go to Ktor's logger.

---

## Architecture

### Modules

The application is split into Gradle modules, so that each layer can only use what its build file declares. A module can't see anything above it, so these rules are enforced by the compiler rather than by convention:

| Module | Packages | Depends on |
|---|---|---|
| `commerce-validation` | `validation` | `kotlin-result` |
| `commerce-core` | `domain`, `service` | `commerce-validation`, `kotlin-result`, coroutines |
| `commerce-http` | `http`, `api`, and the frontend build | `commerce-core`, Ktor, Jackson |
| `commerce-app` | `infrastructure`, `Dependencies`, `Fixtures`, `EventLogger`, `main` | All of the above, Netty, logback |

- **`commerce-core` has no framework or infrastructure.** Its only libraries are `kotlin-result` and coroutines, so the domain and services can't log, use Ktor or reach a repository's implementation.
- **`commerce-http` doesn't know about infrastructure.** It's given the services and never sees the repositories they're built from.
- **`commerce-app` puts everything together.** It's the only module that knows every other one, which is why `main` lives there rather than in `commerce-http`: it builds `Dependencies`, which needs the infrastructure.
- **`api` is for what a module's public types expose,** such as `commerce-core`'s `Result` and `SharedFlow`, and `implementation` is for what it only uses inside. A module above sees an `api` dependency without declaring it.
- **Every module applies `commerce.kotlin`,** a convention plugin in `build-logic`, which sets the JVM toolchain, the compiler's return-value check, warnings as errors, JaCoCo and `kotlin.test`. Versions are in `gradle/libs.versions.toml`, and Ktor's in its own catalog.
- **`gradle.properties` turns on parallel builds, the build cache and the configuration cache,** so an unchanged `./gradlew check` takes a second or two. The npm tasks declare their inputs and outputs, so they're skipped and cached like the Kotlin ones. `commerce-app`'s tests stay in one JVM: splitting them between several was slower, because each JVM repeats the slow start of Konsist, Ktor and Jackson.

### Layers

```
frontend (React)
    │  JSON over HTTP, Server-Sent Events
http        Routing.kt, AdminRouting.kt, Serialization.kt
    │
api         Wire DTOs and domain-to-DTO mapping
service     CartService, CheckoutService, AdminService
    │
domain      Aggregates, events, errors, and repository and payment interfaces
validation  Validation functions and their errors, used by the domain

infrastructure   In-memory repositories, the fake payment processor, periodic jobs,
                 the revenue projection
```

`domain` and `service` hold the application's logic, and don't schedule work, log or use any framework. Infrastructure depends on them and never the other way round. They do use coroutines, because their functions suspend, repository interfaces expose their events as a `SharedFlow`, and services publish their own events and errors on flows.

Routes call services and never touch repositories. Services return domain objects, and routes convert them to DTOs with `toApi`.

### Packages follow the domain

Within `domain`, `service` and `infrastructure`, each part of the business has its own package, so everything about carts is in `domain.cart`, `service.cart` and `infrastructure.cart`.

| Package | `domain` | `service` | `infrastructure` |
|---|---|---|---|
| `cart` | `Cart`, its events, errors and repository | `CartService` | `InMemoryCartRepository` |
| `product` | `Product`, its translations, events and repository | | `InMemoryProductRepository` |
| `inventory` | `InventoryItem`, `Reservation`, their events, errors and repository | | `InMemoryInventoryRepository` |
| `order` | `Order`, its events and repository | | `InMemoryOrderRepository` |
| `payment` | `PaymentProcessor` and its events and errors | | `FakePaymentProcessor` |
| `checkout` | | `CheckoutService` | |
| `admin` | | `AdminService` | |
| `revenue` | | | `RevenueService` |

What several of them share stays at the layer's root: `Money`, `DomainEvent` and `DomainError` in `domain`; `now()`, `eventFlow()`, `ServiceError`, `ServiceEvent` and `ProductShortage` in `service`; and `PeriodicJob` in `infrastructure`.

A sealed type's subtypes must share its package, so each family is sealed on its own, such as `CartEvent`, `CartError` or `CartServiceError`, while `DomainEvent`, `DomainError`, `ServiceError` and `ServiceEvent` are only markers. Nothing needs to match those exhaustively: `/events` converts each flow with its own family's mapping before merging them, and the logger only checks a message's type.

### Separate wire types

The `api` package has its own `Cart`, `CartItem`, `Product`, `AdminProduct`, `ProductText`, `Checkout`, `Order`, `Money`, `FieldProblem` and event types, separate from the domain ones. This lets the API differ from the domain model.

### Manual dependency injection

`Dependencies` is a plain class that builds the repositories and services, with no DI framework. Its constructor takes repositories as default arguments, so tests can substitute one, such as `InterleavingCartRepository`. It also seeds the data from `Fixtures`, which means the tests run against the same starting data as the real server.

### Background work is a service method on a timer

The work itself is an ordinary service method, `CartService.updateSnapshots` or `CheckoutService.expireReservations`. Each does one run, publishes what happened and returns it, so it can be tested by calling it, with no timer involved.

`PeriodicJob` in `infrastructure` provides only the timer. `Dependencies` builds one for each method, and `main` starts them with `launchIn` on the Ktor `Application`, so they stop with the server.

- They run on `Dispatchers.Default` with a default interval of 5 seconds.

### How far CQRS goes

Separation of commands and queries is lightweight:

- **Commands** go through an aggregate that decides what happened, producing an event that's then saved.
- **Queries** read from the repositories and compose read models, such as cart plus product details or product plus availability.
- **Published events** are streamed to subscribers. The event log UI is effectively a client-side projection.

There's no separate read store: reads and writes share a repository.

---

## Lifecycle of a shopping session

This follows one shopper from opening the shop to placing an order, naming the parts of the application each step goes through. The sections after this explain each part in detail.

Every change takes the same path through the layers:

```
App.tsx ──HTTP──▶ Routing.kt ──▶ CartService / CheckoutService ──▶ aggregate decides an event
                                                                        │
   EventLog.tsx ◀──SSE── /events ◀── repository's events flow ◀── repository saves it
                                              │
                                              └──▶ EventLogger (logback)
```

After each action, the shop reloads the cart, its checkout and the products, whether or not the action worked, rather than trusting the response.

### 1. Opening the shop

`GET /` serves the shop's bundle from `commerce-http`'s static resources. `App.tsx` then makes three requests and opens the event stream:

- **`GET /products`** lists the products with their availability. `CartService.findProducts` reads `InMemoryProductRepository`, and `findAvailability` asks `InMemoryInventoryRepository` for on-hand stock minus reserved stock, counting an expired reservation's stock as available.
- **`GET /cart/{id}`** loads the cart. There's one cart, which `Dependencies` creates at startup with a fixed ID that the frontend hard-codes, so a shopper never creates one. `InMemoryCartRepository` rebuilds it by replaying its events on top of its latest snapshot.
- **`GET /cart/{id}/checkout`** finds a checkout that's still running, so a reloaded page picks it up where it left off. A 404 means there isn't one.
- **`GET /events`** is opened by `EventLog.tsx`, which shows every event from here on.

### 2. Filling the cart

| Action | Request | Domain decision | Event |
|---|---|---|---|
| Add a product | `POST /cart/{id}/items` | `Cart.addItem` | `CartItemAdded` |
| Change a quantity | `PATCH /cart/{id}/items/{productId}` | `Cart.updateQuantity` | `CartItemQuantityUpdated` |
| Remove a line | `DELETE /cart/{id}/items/{productId}` | `Cart.removeItem` | `CartItemRemoved` |

`CartService` loads the cart, and the `Cart` decides the event or refuses, such as for an invalid quantity. For an increase, the service also checks availability with the inventory repository, but [holds nothing](#adding-to-a-cart-holds-nothing), so two shoppers can both add the last unit. `InMemoryCartRepository` saves the event only if the cart's version hasn't changed since it was read, then publishes it.

In the background, `PeriodicJob` runs `CartService.updateSnapshots` every 5 seconds, so a cart doesn't have to replay its whole history each time it's read.

### 3. Starting a checkout

`POST /cart/{id}/checkout` calls `CheckoutService.start`, which [does two things in order](#starting):

1. **Reserve the stock.** It builds a `Reservation` that records the cart's version and each product's current price, and `InMemoryInventoryRepository.reserve` holds every line or none. It saves a `StockReserved` for each line, or returns `InsufficientStock` naming every short line. The prices on the reservation are what the shopper pays, even if an admin changes a price afterwards.
2. **Hold the cart.** `Cart.startCheckout` decides a `CartCheckoutStarted`, after which the cart refuses item changes with `CheckoutInProgress`. If the cart changed while the stock was being reserved, the save fails and the stock is released as `CART_CHANGED`.

Starting again while a checkout is running returns the same checkout. The shop shows the checkout's total, a countdown to its `expiresAt` 10 minutes away, and the fake processor's test cards.

### 4. Paying

`POST /checkout/{id}/complete`, with the chosen card's token, calls `CheckoutService.complete`. This [runs to the end](#completing) even if the shopper closes the page:

| Step | Component | Event |
|---|---|---|
| Stop the reservation from expiring | `InMemoryInventoryRepository.beginCompletion` | None: `Completing` is a status, not a stock change |
| Check every product still exists | `InMemoryProductRepository` | None |
| Take the money | `FakePaymentProcessor.authorize`, then `capture` | `PaymentAuthorized`, `PaymentCaptured` |
| Empty the cart | `HeldCart.checkOut`, saved to `InMemoryCartRepository` | `CartCheckedOut` |
| Record the sale | `Order`, saved to `InMemoryOrderRepository` | `OrderPlaced` |
| Turn the held stock into a sale | `InMemoryInventoryRepository.commit` | `StockCommitted` for each line |

The shop then thanks the shopper and shows the empty cart. `RevenueService` adds the `OrderPlaced` to its running total, which the admin page receives live from `/admin/revenue`, and the order appears in the admin page's order history.

**If the card is declined,** the route returns 402 with the reason, the processor publishes `PaymentFailed`, and `abandonCompletion` makes the reservation active again. The checkout keeps its stock and its prices, so the shopper can try another card.

### 5. Leaving without paying

- **Cancelling** calls `POST /checkout/{id}/cancel`. `CheckoutService.cancel` releases the reservation as `CANCELLED`, which saves a `StockReleased` for each line, and lets go of the cart with `CartCheckoutEnded`, so its items can change again.
- **Letting it expire** needs no request. From `expiresAt`, the stock counts as available and the cart can change again. When the shop's countdown reaches zero, it reloads to ask the server, since the two clocks can differ. Within 5 seconds, `PeriodicJob` runs `CheckoutService.expireReservations`, which saves a `StockReleased` with the reason `EXPIRED`. The cart's hold is ended with `CartCheckoutEnded` the next time the shopper changes it or starts another checkout.

[Expiry is logical first and physical later](#expiry-is-logical-first-and-physical-later) explains why nothing depends on the sweep running on time.

---

## Domain model

There are five kinds of domain object:

| Concept | What it models |
|---|---|
| `Cart` | A shopper's basket: the products they've chosen and how many of each, before they check out. |
| `InventoryItem` | The stock of one product: how many are on hand, how many are held for checkouts, and every change to those counts. |
| `Reservation` | A checkout in progress: the stock held for a cart at the prices it was offered, until the purchase is completed, cancelled or expires. |
| `Order` | A completed purchase: what was bought, how many, and at what price, as it was at the time. |
| `Product` | Something the store sells: its SKU, its name and description in each language, and its price. |

### Deciding is separate from applying

`Cart`, `InventoryItem`, `Product` and `Order` split a change into two steps:

- **Decide:** `Cart.addItem`, `InventoryItem.receive` and `Product.update` validate the request and return `Result<Event, Error>`. They don't change anything.
- **Apply:** `applyEvent` takes an event and returns a new immutable aggregate.

The aggregate's state therefore only ever changes through events, and replaying a log uses the same code as a live change. `testReplayingLedgerGivesCurrentState` checks this for inventory.

### Invalid objects are hard to construct

- `Cart`, `InventoryItem` and `Product` have private constructors, so they can only be created through their factories and events.
- `CartItem`'s factory is `internal`.
- `CartCreated` has a private primary constructor that fixes its sequence number at 0. `ProductCreated` does the same. `@ConsistentCopyVisibility` stops `copy` from getting around this, and `InventoryItem` and `Product` use the same annotation.
- `Money`, `Sku`, `ProductText` and `ProductTranslations` have private constructors and a validating `of` that returns a `Result`, so a value that exists is valid.
- `init` blocks enforce constructor invariants, including `reserved in 0..onHand` and a non-empty `Reservation` with no repeated product.

### Time is passed in

Domain methods take an `Instant` rather than reading the clock, so they stay pure and testable. `now()` in `service/Clock.kt` is the only place that reads the system clock, and services take it as an injected `clock`.

## Event sourcing and persistence

### Carts: the event log is the truth

`InMemoryCartRepository` stores an append-only list of events per cart. `findCart` rebuilds a cart by replaying events on top of the latest snapshot.

### Publishing happens at the repository

Each repository owns a `SharedFlow` of its events, and services simply expose it, as in `cartRepository.events`. This puts publishing in the one place that knows an event was really saved. 

### Event flow configuration

Every flow of events or errors comes from `eventFlow` in `service`, whether it carries a repository's events or a service's own events or errors:

- **Replay of 5**, so a new subscriber gets the most recent events.
- **A buffer of 1024**, so a burst doesn't make publishers wait.
- **`DROP_OLDEST`**, so publishing never suspends. A subscriber more than 1024 events behind loses the oldest.

### The event stream and logging

Application code doesn't log. Its state and actions are all published, so `Dependencies.events` merges every flow into one `Flow<Any>`, and `launchEventLogger` writes that stream to logback as JSON under the `io.dfox.commerce.EventLogger` logger. That's the only logging in the application's own code, although Ktor still logs for itself.

| Message | Published by | Level |
|---|---|---|
| Domain events | Repositories | INFO |
| `PaymentEvent`, on the processor's `events` flow | The payment processor | INFO |
| `PaymentFailed`, on the processor's `errors` flow | The payment processor | WARN |
| `ServiceEvent`, on a service's `serviceEvents` flow | Services | INFO |
| `ServiceError` | Services, for every error they return | WARN |
| `ServiceFailure`, on a service's `errors` flow | Services | ERROR, with the cause |

The stream has no message type of its own, so the things on it don't need to know about it, and the logger chooses each level from the message's type. For example: `{"type":"StockReceived","productId":"…","sequenceNumber":1,"createdAt":"…","quantity":3}`.

The logger decides how messages become JSON, so the domain needs no serialization annotations:

- **It adds `type`**, the class name, because most messages don't say what they are.
- **An exception is its text.** A failure's stack trace goes to logback as usual, rather than into its JSON.
- **A `ReservationStatus` is its text**, because some statuses have no fields for JSON to show.
- **A validation error says which one it is**, with its own `type`, because several have the same fields.
- **A locale is its tag**, such as `es-MX`, as a key or a value.
- **A message that can't be converted is logged as text**, so that it can't stop everything after it from being logged.

Each service publishes every error it returns on an `errors` flow, as well as returning it, so an error reaches the event stream whoever called the service. A service error is a warning because a caller can cause it, and it has already been reported to that caller. A background failure has no caller to tell, so the log is the only place it appears.

This is separate from the event log in the UI. `/events` sends only domain events, including what the payment processor did and refused, because it's a view of the domain for clients, whereas the event stream is for operating the application. Anything else that needs to see everything can collect the event stream too, and it will get its own subscription.

### Revenue

The `RevenueService` demonstrates how an event stream can be used to project data from across the system. The service tracks completed orders and keeps that up to date with historic sales so the application can provide live revenue updates to the admin page as users buy products.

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
| Changing or checking out the cart | Releases its expired checkout's reservation before letting go of the cart, so a completion that read the clock just before expiry fails rather than taking money |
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
    │  ◀───────────────────
    │    abandonCompletion,
    │    payment failed
    │ cancel, expiry, or the cart changed before the checkout held it
    ▼
  Released(CANCELLED | EXPIRED | CART_CHANGED)
```

| Status | `beginCompletion` | `abandonCompletion` | `commit` | `release` | Sweep |
|---|---|---|---|---|---|
| `Active`, not due | → `Completing` | Throws (bug) | Throws (bug) | → `Released(reason)` | No change |
| `Active`, due | → `Released(EXPIRED)`, returns `ReservationClosed` | Throws (bug) | Throws (bug) | → `Released(reason)` | → `Released(EXPIRED)` |
| `Completing` | `ReservationInProgress` | → `Active` | → `Committed` | `ReservationInProgress` | No change |
| `Committed` | `ReservationClosed` | `ReservationClosed` | No-op, success | `ReservationClosed` | No change |
| `Released` | `ReservationClosed` | `ReservationClosed` | `ReservationClosed` | No-op, keeps original reason | No change |

**`Completing` exists** so that a reservation can't expire or be cancelled while payment and the cart update are happening. Nothing can release it, because its payment may already have been taken.

**A payment that doesn't go through makes the reservation active again**, still holding its stock, so the shopper can try another card in the same checkout. If it's past its expiry time by then, it expires as usual.

**Releasing is idempotent and keeps the first reason.** A checkout that expired and is then cancelled still reports `EXPIRED`.

**Stock history and reservation status are recorded differently.** Stock changes are on the ledger, and reservation status is stored as a plain field. `Completing` has no event, because it doesn't change stock.

---

## Checkout

`CheckoutService` coordinates three repositories and acts as a small process manager. Cart and inventory are separate aggregates with no shared transaction, so the flow relies on ordering, version checks and compensation.

### Starting

1. Find the cart, or return 404.
2. If the cart already has an active checkout, return it. Repeating a start is safe, including while another request is completing.
3. If a checkout that has ended, such as one that expired, still holds the cart, end it.
4. Reject an empty cart, and find every product in it, or return `ProductsNotFound` with every one that's gone.
5. Build a reservation that records the **cart version** it was made from and each product's **current price**, then reserve.
6. Hold the cart with `CartCheckoutStarted` at its next version, so that its items can't change. If the cart changed since step 1, the save fails, the reservation is released as `CART_CHANGED`, and the start returns 409, before any money is involved.

If another request reserved after step 2, `ActiveReservationExists` carries the winner and is returned as a success, so concurrent starts converge on one checkout.

### Prices are fixed when a checkout starts

The cart always shows current prices, and starting a checkout copies them onto the reservation's lines as `unitPrice`. From then on the shopper pays those prices, even if a product's price changes, and the API reads a checkout's prices from its lines rather than from the product. `Reservation.total` is the amount that payment would charge, and completing the checkout copies the prices onto an order.

The prices are on the reservation rather than in a separate store because it's one write. A separate store would need a second write with no shared transaction, so a checkout could exist without prices. Keeping them together also means that concurrent starts and repeated completes need no extra code to agree on prices. The cost is that an inventory type holds a field that inventory doesn't use.

### Completing

```
findReservation
  └─ NonCancellable:
       beginCompletion            Active → Completing (expiry can no longer take it)
       find every product         the order records them, so all must exist
         └─ missing   → abandonCompletion   Completing → Active, 409 naming every one
       authorize, then capture    take reservation.total from the card
         └─ fails     → abandonCompletion   Completing → Active, 402, 400 or 503
       save CartCheckedOut        the checkout holds the cart, so this can't conflict
       save OrderPlaced           the record of the sale
       commit                     Completing → Committed, stock sold
```

The order is deliberate: "so that a failure can't lose a sale, strand stock or take money for nothing."

**An order is placed once the money is taken.** It's saved after the cart and before the commit. Its ID is the checkout's, and only one request gets past `beginCompletion`, so retrying can't place a second one. It copies each product's SKU and every translation, because looking them up later would let a rename rewrite past sales, and keeping them all means that it can be shown in any language afterwards. The products are found before any money is taken, because nothing after the payment may fail. If any are gone, completing returns `ProductsNotFound` with every one of them, and the checkout stays active with nothing charged.

**The checkout holds the cart, so the two aggregates can't disagree.** `CartCheckoutStarted` puts the cart in a checking-out state at its next version, and the `Cart` itself refuses item changes in that state, so the version check makes the hold atomic. A change that slips in between reading the cart and holding it makes the hold's save fail, before any payment, and the stock goes back. Completion then can't meet a changed cart, so nothing after the payment can fail for a business reason, and no payment needs undoing. The shopper is never sold something different from what the reservation holds. Cancelling ends the hold with `CartCheckoutEnded`. An expired checkout needs no timer: `releaseEndedCheckout` ends its hold the next time the cart is changed or checked out. It releases the reservation first, because until then expiry is only a reading of the clock, and a completion that read its clock just before expiry could still begin. If that completion got in first, the cart stays held and the change is refused with `CheckoutInProgress`. `testCompleteFailsAfterACartChangeLetGoOfTheExpiredCheckout` and `testACartChangeKeepsTheHoldIfCompletingBeganFirst` cover both orders. `testStartReleasesTheStockWhenTheCartChangesBeforeItIsHeld` and the HTTP-level equivalent cover the race.

**`NonCancellable` makes completion finish.** If the caller disconnects partway through, stopping "would leave the reservation completing forever, holding its stock and blocking its cart." `testCompleteFinishesEvenIfTheCallerIsCancelled` covers this.

**Failures after the payment are bugs.** Once the money is taken, a failing cart save, order save or commit is a bug rather than a business outcome, so each throws an `IllegalStateException` saying which guarantee it relied on, such as that only the checkout can change a cart it holds.

### Payment

`PaymentProcessor` is a domain interface modelled on card processors' APIs, such as Stripe's manual capture, Adyen's authorise and capture, and Braintree's authorize and settle. Authorizing holds money on the card, capturing takes it and voiding releases the hold. Checkout captures straight after authorizing, because the checkout holds its cart, so nothing after the payment can conflict and no payment needs undoing. `void` is part of the interface because every vendor has one, but checkout doesn't need it.

- **Every call takes an idempotency key**, and repeating a call with the same key returns its first result, so a timed-out call can be retried. Capture and void are keyed by the authorization, so neither can happen twice. Each attempt to complete gets its own authorization key, so that after a decline the same checkout can try another card.
- **The shopper's card is a token**, as a vendor's client library would make in the browser, so card details never reach the server. `FakePaymentProcessor` decides each payment from tokens named after Stripe's test payment methods, such as `pm_card_visa`, which succeeds, and `pm_card_chargeDeclinedInsufficientFunds`. The shop offers these as test cards.
- **A decline is the shopper's to fix**, so it's a 402 with the reason, as Stripe answers card errors. An unknown token is a 400, and an unavailable processor is a 503. Each leaves the checkout active.
- **The processor publishes what it did**, as a vendor's event feed or webhooks do, on its own `events` flow: `PaymentAuthorized`, `PaymentCaptured` and `PaymentVoided`. Each call it refuses or can't complete is a `PaymentFailed` on its `errors` flow, as well as being returned. Authorizing takes a `reference`, as Adyen's merchant reference or Stripe's metadata do, and checkout passes its ID, so every event names its checkout. A repeated call publishes nothing, because nothing happened again. Both flows reach the event log in the UI and the logged event stream, where a failure is a warning.

### Idempotency

| Repeated call | Result |
|---|---|
| `start` with an active checkout | Returns the same checkout |
| `complete` after success | Returns the same result, with no changes and no more money taken |
| `complete` after a decline | Tries again with the card it's given |
| `cancel` after cancel or expiry | Returns its status, with no changes |
| `complete` or `cancel` while completing | 409 `CHECKOUT_IN_PROGRESS` |
| `complete` after a release, or `cancel` after commit | 409 saying how it closed, such as `CHECKOUT_CANCELLED` or `CHECKOUT_COMPLETED` |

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

Results use `kotlin-result` (`com.michael-bull.kotlin-result`). The compiler flag `-Xreturn-value-checker=full` reports ignored return values, and every warning fails the build, so a `Result` can't be dropped by accident. A deliberate discard has to be written as `val _ = …`.

**`unwrap` is only for tests.** Unwrapping a result means the caller knows it can't be an error, and that knowledge belongs with the type. So a value that's always valid comes from a factory that can't fail, such as `Money.zero` or `ProductTranslations.forMissingProduct`. A cart that a checkout holds is reached through `Cart.heldBy`, whose `HeldCart` ends or buys it without a `Result`. A failure that only a bug could cause is handled explicitly with an `IllegalStateException` that says why. `SourceRulesTest` fails the build if main code imports `unwrap`, or the other accessors that throw for an error such as `expect` and `getOrThrow`, except in `Dependencies`, whose seed data is allowed it for now.

### Each layer has its own error types

Errors are sealed hierarchies, so every `when` is exhaustive and a new error forces each mapping to be updated.

```
Domain:   CartError ◀── CartRepositoryError   InventoryError, PaymentError   ProductError   ValidationError
              │                                  │                           │              │
Service:  CartServiceError              CheckoutServiceError            AdminServiceError ◀─┘
              │                                  │                  │
HTTP:     status code + ApiError
```

- **A domain error is passed on as it was, wrapped.** Each service returns what the domain refused inside one case per domain hierarchy, such as `CartServiceError.CartRefused`, `CheckoutServiceError.PaymentRefused` or `AdminServiceError.ProductRefused`, rather than copying each error into a class of its own. Routes match the wrapper and then the domain error inside it, so both levels are exhaustive.
- **A service's own errors are what the domain can't say,** such as `CartEmpty`, `ProductsNotFound`, every problem with a product's values, or a shortage that names its products. Service errors add what the domain doesn't know. `ProductShortage` adds a product's translations to the domain's `StockShortage`, and the HTTP layer picks the language, so services stay free of it and the message can name the product.
- Each service's errors are nested in its own sealed interface, as with `ApiError`, so an error such as `InsufficientStock` can have a version in each layer. A file that uses both imports the domain's under an alias, such as `RepositoryInsufficientStock`.
- All three services' hierarchies extend `ServiceError`, and each service publishes the errors it returns on an `errors` flow, for the event stream.
- Background work has no caller to explain an error to, so a failure is a `ServiceFailure` holding the exception. These are also part of their service's error hierarchy, such as `CheckoutServiceError.ReservationExpiryFailed`, so they're published on its `errors` flow. Routes treat receiving one as a bug, and the logger checks for `ServiceFailure` first so that it stays an ERROR with its cause.
- **Impossible cases throw.** A wrapped domain error can be one that the operation can't produce, such as `CartAlreadyExists` when changing an existing cart, or `AuthorizationClosed` when a checkout captures the authorization it has just made. The type system allows those cases, so the routes have them, but reaching one indicates a bug. Where a service handles a result itself, such as what `reserve` refused, it throws for those cases instead.
- **The logger tags a wrapped error with its type,** which it does for every `DomainError` and `ValidationError`, such as `{"type":"CartRefused","error":{"type":"CartVersionConflict",…}}`, because several domain errors have the same fields.

### Validation

Each rule is a function in the `validation` package, such as `maxLength` or `required`, that returns a `Result` with a `ValidationError`. `collect` runs several checks and reports every error, so a form can mark every wrong field at once. `field` wraps an error in `FieldInvalid` to say which field it's about, at each level, so the Spanish name's error is under `translations`, then `es`, then `name`. A check with several errors, such as the translations, is passed to `collect` as one `ValidationErrors`.

`Product.create` and `update` take the raw SKU, text keyed by language tag, and price, and check them in one `collect`, so a request gets every problem in one response. The API sends each one as a `FieldProblem` with a path, a code and its values, such as `{"field":"translations.es.name","error":"MAX_LENGTH_EXCEEDED","expected":200,"actual":201}`.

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
| `POST /checkout/{id}/complete` | Complete, paying with the `paymentMethod` token in the body. Safe to retry. |
| `POST /checkout/{id}/cancel` | Cancel. Safe to retry. |
| `GET /events` | SSE stream of cart, stock, product, order and payment events, and payment failures |
| `GET /admin/revenue` | SSE stream of the money made from orders |
| `GET /admin/orders` | All orders, newest first |
| `GET /admin/products` | All products with their versions and stock levels |
| `POST /admin/products` | Create a product, with no stock. Returns 201. |
| `PUT /admin/products/{id}` | Change a product's translations and price, sending the version that was read |
| `POST /admin/products/{id}/stock/receive` | Add stock |
| `POST /admin/products/{id}/stock/remove` | Remove stock that isn't reserved |
| `GET /` | The shop, from static resources |
| `GET /admin` | The admin page, from static resources |

Checkout actions are `POST` sub-resources such as `/complete` and `/cancel`, because they're commands rather than state replacements *(inferred)*. Mutations return the full updated cart or checkout.

### Status codes

| Status | Meaning | Body |
|---|---|---|
| 400 | Invalid quantity, quantity or stock over the limit, invalid product, unknown payment method, malformed ID or body | `ApiError`, except for a malformed ID or body |
| 402 | The card was declined | `ApiError` with the reason |
| 404 | Unknown cart, checkout, product or cart item | Empty |
| 409 | Valid request that conflicts with current state: cart or product changed, insufficient stock, checkout in progress or closed, products in the cart gone, empty cart, duplicate SKU | `ApiError` |
| 503 | The payment processor is unavailable | `ApiError` |

`ApiError` is JSON with a stable `code` and the values a message needs, such as `{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"…","name":"Dutch Oven","available":2}]}`. The client owns the wording, so all translations live in one place. `frontend/src/apiError.ts` mirrors the type and turns it into a message, joining every shortage together. Any other failure shows the client's fallback message with the HTTP status.

### Language

Product text in a response follows the request's `Accept-Language`, which `Locale.LanguageRange.parse` reads with its weights. A header that can't be read is treated as asking for nothing, so it gets the default language rather than an error. The API mapping layer resolves it, so services and the domain never see a current language, and `sortedByName` sorts for that language in the same place. The `/events` stream uses the default language, because it's diagnostic and browsers can't set headers on an `EventSource`.

A translation's language tag is checked by `languageTag` in the `validation` package, which reads it strictly with `Locale.Builder`. `Locale.forLanguageTag` would quietly drop what it can't read, turning `es-MX-!!` into `es-MX`. `ProductTranslations.parse` reads every tag this way when a product is created or updated, so a tag that isn't well formed is one of the product's problems, reported with the rest under the tag as it was sent, such as `translations.es-MX-!!`. Its text is still checked, so both can be fixed at once. `und` is well formed but has no language, so `ProductTranslations` rejects it. Tags that read as the same locale, such as `es-MX` and `es-mx`, are each reported as `DUPLICATE_KEY`, rather than one quietly replacing the other. Tags are written in their standard case, such as `es-MX`, in responses and in the logs.

### Server-Sent Events

SSE fits because the data only flows from server to client, and it works over plain HTTP with browser-managed reconnection *(inferred)*.

- **Merged streams:** cart, inventory, product and order flows, and the payment processor's events and failures, are merged into one endpoint, so a client gets one view of the system. The merge doesn't guarantee an order across the six flows, which is why the client sorts events itself.
- **One kind of message:** every event is a default SSE message, with its type in the data. A client therefore gets every event without listing their names, including ones it doesn't know about yet.
- **A typed payload:** `api.Event` is a sealed class with one case per domain event, holding only that event's fields. It follows the same pattern as `ApiError`: a stable `type` and the values needed, with the client owning how they're shown. The JSON is flat, such as `{"type":"StockReleased","productId":"…","sequenceNumber":2,"createdAt":"…","quantity":3,"reservationId":"…","reason":"EXPIRED"}`. A new domain event fails the exhaustive `when` in its family's `toApi`, such as `CartEvent.toApi()`, so it can't be left out by accident.
- **Stable IDs:** `{cartId}:{seq}`, `inventory:{productId}:{seq}`, `product:{productId}:{seq}`, `order:{orderId}:{seq}` and `payment:{seq}`, where a payment's sequence number counts all of the processor's events. The prefixes stop the streams from colliding, and the client uses these IDs to discard duplicates.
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

- **The form shows one language at a time**, to leave room for the rest of the panel. Buttons pick the language and mark any with no translation. If the language showing has no problem, a failed save switches to one that does, and flags each language with a problem on its button, so a mistake can't be hidden in a language that isn't showing.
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

## Testing

`./gradlew test` runs every module's tests, and the frontend's:

- **The server's tests** use `kotlin.test`. Domain and service tests call the code directly with in-memory repositories and an injected clock, so expiry and races can be set up exactly, and `ServerTest` drives the HTTP API through Ktor's test host.
- **Each test lives in the lowest module that has what it needs.** Domain and validation tests are beside their code. The service tests, the infrastructure's and `ServerTest` use the in-memory repositories and `Dependencies`, so they're in `commerce-app`. Test helpers for products are `commerce-core`'s test fixtures, so both modules' tests can use them.
- **`SourceRulesTest` checks the design rules that the compiler can't.** It uses [Konsist](https://docs.konsist.lemonappdev.com/) to read every module's code as Kotlin declarations, and fails if main code unwraps a `Result`, anything in `commerce-core` but `now()` reads the clock, `commerce-http` imports a repository, a domain object has a `var` or mutable collection, a string-wrapping value class or an aggregate has a public constructor, an event or error family doesn't extend its marker, or a package doesn't match its directory. Each failure names the line and says what to do instead.
- **The frontend's tests** use Node's built-in test runner (`node:test` and `node:assert`), through the `testFrontend` task, so they need no test library. Node can't load the app's JSX or JSON imports itself, so esbuild bundles each test first, into `commerce-http/build/frontend-test`. There's no DOM, which is why `i18n.ts` only sets the page's language when there is a `document`, and web storage is turned off so the saved language is simply unavailable. They cover the logic that doesn't need a browser, such as reading typed prices, ordering the event log and explaining API errors.

GitHub Actions runs `./gradlew check` on every push to `main` and every pull request, from `.github/workflows/check.yml`. It caches Gradle's caches through `setup-gradle`, and Node and `node_modules` separately, because Gradle downloads Node into the project.

`./gradlew testCodeCoverageReport` runs the server's tests and writes one coverage report across every module to `commerce-app/build/reports/jacoco/testCodeCoverageReport/html`. It's one report because the services are tested from `commerce-app`, so a module's own report would show them uncovered. The `collect` overloads in `CollectOverloads.kt` are left out, because each only passes its results on to the `collect` that takes a list, which is tested.

## Known gaps and open questions

### When real payment or persistence is added

1. **A hold can be left on the card.** If capturing fails after authorizing, or an authorization timed out but went through, the hold stays until the card's issuer drops it, because nothing voids it, and the next attempt has a new key.
2. **A `Completing` reservation can get stuck.** `NonCancellable` handles caller cancellation only. An exception or a process crash between `beginCompletion` and `commit` would leave the reservation `Completing` forever, and could leave money held or taken with no order, because nothing sweeps that state. Retrying `complete` returns `CheckoutInProgress`, so a retry can't recover it either. This can't outlive a restart today because everything is in memory, but it could with a database.
3. **Cart save, order save and commit aren't atomic.** A crash between them could empty the cart with no order, or leave an order whose stock is still held. This is the same recovery problem as item 2.
4. **The inventory lock is global.** All stock operations across all products are serialized, and availability checks scan every open reservation. This is fine for an example, but a database implementation should use narrower locking.
5. **A bug part way through an inventory change leaves what it had written.** `change { … }` only throws for a bug, but whatever the block wrote before throwing stays, and its events aren't published, whereas a database transaction would roll back. Nothing reachable through the repository can throw part way today.

### Behaviour worth confirming

6. **Cancelling after the expiry time but before the sweep records `CANCELLED`, not `EXPIRED`.** `release` doesn't check `isExpiredAt`. `testCancelAfterExpiryKeepsTheExpiredStatus` only covers a cancel after the sweep has run. The stock outcome is the same either way.
7. **The frontend can stop checking for expiry when its clock is ahead of the server's.** The effect in `CheckoutPanel` runs only when `expired` changes. If the first check finds the checkout still active, the timer stays at 0:00 and nothing checks again until the user acts.
8. **The UI doesn't react to other clients' changes.** The cart and availability only refresh after the user's own actions or on page load, even though the SSE stream carries the information needed. This also means stock can look stale.
9. **`GET /cart/{id}/checkout` returns 404 for both an unknown cart and a cart with no checkout**, so a client can't tell them apart. The frontend treats both as no checkout.

### Inconsistencies

10. **A client can receive up to 30 replayed events on connect**, 5 from each of the six flows, in no particular order across them.
11. **`api.Event` and `LogEvent` are kept in step by hand.** Each side's compiler catches a missing case on its own side, but nothing checks that the two match, so a field renamed on the server would still compile on the client. The same is true of `ApiError` and `apiError.ts`.

### Follow from the admin page

12. **`/admin` has no authentication.** Anyone who can reach the server can change prices and stock, and it listens on all interfaces. This is accepted for a demonstration. `adminRoutes` keeps every such route in one place for when that changes.
13. **Deleting a product would leave a cart that can't be fixed.** Reading or changing a cart, starting a checkout and completing one all report every product that's gone as a 409 `PRODUCTS_NOT_FOUND`, before anything is reserved or charged. But the shop can't then show the cart, so the shopper can't remove those items. Nothing can delete a product, so this can't happen today, but adding deletion would need a way to show such lines as unavailable, or to retire products instead. A checkout's own lines still fall back to an empty name and SKU.
14. **Saving without changing anything still records a `ProductUpdated`**, which a future subscriber would need to allow for.
15. **The two pages each bundle their own copy of React**, because esbuild's code splitting isn't enabled. That keeps the build simple, at the cost of about 300 KB per page.

### Limits of the event stream

16. **Failures outside the services aren't on the event stream, by design.** The stream covers the application's own state and actions, so Ktor's errors stay with Ktor's logger. A malformed ID or body gets its 400 before any service runs, and nothing is logged for it. An unexpected exception, which indicates a bug, is logged by Ktor.
17. **Most seed data isn't logged.** `Dependencies` seeds its data before anything can collect the event stream, so the logger only gets the replay of the last 5 events from each flow at startup.
18. **The event stream has no overall order.** Each flow stays in order, but merging them means that events from different flows can appear in either order, such as a product's `StockReceived` before its `ProductCreated`. Each event's `createdAt` shows when it happened, and the log's own timestamp doesn't.
19. **The log can still miss events.** A subscriber that falls more than 1024 events behind a flow loses the oldest, because publishing never waits for it. The log could also lose whatever is still buffered when the process stops.

### Build

20. **Gradle warns that the Kotlin Gradle plugin was loaded multiple times.** The warning appears whenever the projects are configured, and was there before the configuration cache was turned on. It may be because `commerce-app` applies the Ktor plugin and `commerce-http` the Node plugin, so each subproject gets its own plugin classpath *(inferred)*. Nothing has broken from it so far.
