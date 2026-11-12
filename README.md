# Commerce Example

A small e-commerce application that demonstrates Domain Driven Design, event sourcing and lightweight CQRS. A shopper fills a cart, checks out with stock held for 10 minutes, and pays with a fake card processor. An admin page edits products and stock, returns items from orders, and shows revenue live.

It's a teaching example, so clarity matters more than features. There's no database or DI framework: every component has a simple in-memory implementation, wired by hand, which shows where a production version would plug in. The topics are in memory too, unless Kafka is configured, which shows one such version plugged in. The stack is Kotlin on JVM 21 with Ktor, `kotlin-result` and coroutines, and a React 19 frontend built by Gradle.

This page gives the design in brief. The [`docs/`](docs) folder explains each part in detail, and [`PLAN.md`](PLAN.md) holds what isn't built yet: what's planned, what's out of scope on purpose, and the known gaps.

## Quick start

| Task | Description |
|---|---|
| `./gradlew run` | Run the server. The shop is at http://localhost:8080/ and the admin page at http://localhost:8080/admin |
| `./start.sh` | Run the server with its topics on Kafka. It starts the broker and Redis with `docker compose up -d`, waits for them, and runs `KAFKA_BOOTSTRAP_SERVERS=localhost:9092 REDIS_URL=redis://localhost:6379 ./gradlew run`. Everything is saved in the topics, Redis keeps the repositories' copy of them, and both are kept between starts. `./reset.sh` starts afresh, and `docker compose down -v` deletes both servers' data. `COMMERCE_PORT` sets the port, 8080 unless it's set, and `COMMERCE_ADDRESS` where other nodes reach this one. See [Running as a cluster](docs/cluster.md) |
| `./start-cluster.sh` | Run three servers on Kafka and Redis, as a cluster, on ports 8081 to 8083 with a balancer in front of them on port 8080, so the shop and admin page are where they always are. Their logs are in `build/cluster`, and Ctrl-C stops them. See [Running as a cluster](docs/cluster.md) |
| `./reset.sh` | Clear the application's topics, consumer groups and Redis keys, for a fresh start. A server never clears them itself, since with several nodes one would delete them from under the others. It refuses while a server is running on port 8080. The containers and their volumes are kept |
| `./gradlew check` | Run every module's tests, the architecture rules and the frontend's tests and type check. The Kafka and Redis tests start them in Docker, so Docker must be running |
| `./gradlew build` | Build the project |

Gradle downloads Node and builds the frontend itself, so nothing else needs installing. See [Build and test](docs/build-and-test.md) for working on the frontend.

## Design at a glance

| Decision | Why | Cost |
|---|---|---|
| **[Objects are always valid](docs/domain.md#objects-are-always-valid).** Value objects and aggregates have private constructors and a validating factory that returns a `Result`. | Code that's given a `Sku` or a `Product` can assume it's valid, and never checks again. | Every type needs a factory, and `collect` to report every problem at once. |
| **[Aggregates decide, then apply](docs/domain.md#deciding-is-separate-from-applying).** A method returns an event, and `applyEvent` turns it into a new immutable object. | Every change is recorded as it happened, and replaying history uses the same code as a live change. | Two steps for each change. |
| **[The core is pure, and the compiler enforces it](#architecture).** `domain` and `service` are in a module with no framework, logging or clock. | The business logic can be tested directly, and infrastructure can be swapped. | Wiring is done by hand in `Dependencies`. |
| **[Errors are `Result`s, and exceptions are bugs](docs/errors.md).** Anything a caller can cause is an error class. | Every failure is in the type, and an exhaustive `when` at each layer means a new error can't be forgotten. | Each service wraps each domain error family. |
| **[Nothing logs, everything goes through a broker](docs/events.md).** Repositories save their events to topics, which are the store of record, and services report their events and errors to an operations topic. The topics work as Kafka or Pulsar topics would. | The logs, the event log in the UI, the other contexts and the read models all read topics, so nothing is lost when a reader falls behind, and a broker could replace the in-memory one. | More moving parts, and the logs and the UI see a change a moment after it happens. |
| **[A product's history comes from its events](docs/domain.md#products-prices-and-languages).** The admin page shows every version of a product and what changed in each, rebuilt with the same code as a live change. | Auditing comes for free, since nothing extra is stored. | Each view of the history replays the product's events. |
| **[Returns are choreographed](docs/processes.md).** Each context reacts to the others' integration events, which are published from the saved change that causes them, and subscriptions deliver at least once. The log works as a Kafka or Pulsar topic would, so a broker could replace it. Checkout stays orchestrated, so both patterns can be compared. | Nothing coordinates a return, every step is safe to repeat, and a return finishes after a failure or a lost signal. | The flow is spread across contexts, and the admin sees a return finish a moment after asking for it. |
| **[Sales are a read model that can be rebuilt](docs/events.md#sales-a-read-model-that-can-be-rebuilt).** `ProductSales` is folded from what sales publishes, and the admin page can throw it away and build it again. | It shows that a read model is disposable, and that applying an event twice must be harmless. | It can lag the latest order. |
| **[A cart shows what changed since each item was added](docs/domain.md#what-changed-since-it-was-added).** A cart item records its product's version, and the cart compares that version, loaded from its events, with the current one. The shopper can dismiss the changes, which records the version they were shown. | Changes are worked out from history rather than stored, so nothing has to react when a product is edited. | Every cart read rebuilds one past version per item. |
| **[Adding to a cart holds nothing](docs/checkout.md#adding-to-a-cart-holds-nothing).** Stock is only reserved when a checkout starts. | Abandoned carts can't lock up inventory. | A shopper can find out at checkout that an item has sold out. |
| **[A checkout holds the cart and fixes its prices](docs/checkout.md#the-checkout-holds-the-cart).** A `Checkout` aggregate in sales owns the prices and decides what can happen, and inventory only holds stock for it. | Cart, checkout and inventory share no transaction, so the hold keeps them from disagreeing. Nothing after payment can fail for a business reason, so no payment needs undoing. | Starting writes to inventory and the checkout separately, so a crash between them strands stock until it expires. |
| **[Bounded contexts, with the boundaries checked](docs/contexts.md).** Catalog, inventory, sales and payments are each a package, and use only what the others put in their `published` packages, which `SourceRulesTest` checks. | Inventory and the catalog know nothing of sales, so sales can change without them. | Services still cross contexts directly, and the shared kernel ties orders to the catalog's types. |
| **[Expiry is logical first and physical later](docs/checkout.md#expiry-is-logical-first-and-physical-later).** Reads treat a checkout and its stock as expired from `expiresAt`, and a sweep catches the records up. | Correctness never depends on a timer firing on time. | Expiry is checked in several places. |
| **[Optimistic locking for most aggregates, a lock for each product's stock](docs/concurrency.md).** | Conflicts on a cart or checkout are rare, while many checkouts hold one popular product at once and it must never oversell. | Changes to one product's stock wait their turn. |
| **[Long lists come in pages](docs/http-api.md#long-lists-come-in-pages).** Products and orders are read a page at a time, each page starting after the last item's place rather than after a count of items. | A list can grow without the server or the browser holding all of it, and an item added meanwhile isn't shown twice or skipped. | Products are in SKU order rather than by name, and a reload reads again every page that was showing. |
| **[The server is the source of truth](docs/frontend.md#the-server-is-the-source-of-truth).** The client reloads after every action and does no money arithmetic. | One simple path for state, with no predictions to get wrong. | Extra requests. |

## Architecture

### Modules and layers

The application is split into Gradle modules, so each layer can only use what its build file declares. These boundaries are enforced by the compiler rather than by convention:

| Module | Packages | Depends on |
|---|---|---|
| `commerce-validation` | `validation`: validation functions and their errors | `kotlin-result` |
| `commerce-core` | `domain`: aggregates, events, errors, and repository and payment interfaces<br>`service`: `CartService`, `CheckoutService`, `AdminService` | `commerce-validation`, `kotlin-result`, coroutines |
| `commerce-messaging` | `infrastructure.messaging`: the broker-neutral port, `EventLog` and `EventConsumer`, and `InMemoryEventLog`. Its test fixtures hold `EventLogContract`, which every log must pass | `commerce-core` |
| `commerce-avro` | `infrastructure.avro`: events and stored state as Avro, from the IDL in `src/main/avro`, with each schema's history and `AvroCodec` | `commerce-messaging`, Avro |
| `commerce-kafka` | `infrastructure.messaging.kafka`: `KafkaTopics`, a `KafkaEventLog` for each topic | `commerce-messaging`, `commerce-avro`, Kafka |
| `commerce-store` | `infrastructure.store`: the `Store` port, where repositories keep their copy of the topics, and `InMemoryStore`. Its test fixtures hold `StoreContract`, which every store must pass | coroutines |
| `commerce-redis` | `infrastructure.store.redis`: `RedisStore`, the store on Redis, chosen when `REDIS_URL` is set. Its test fixtures hold `RedisTestServer` | `commerce-store`, Lettuce |
| `commerce-http` | `http`: routes and serialization<br>`api`: wire types and domain-to-wire mapping<br>the React frontend's build | `commerce-core`, Ktor, Jackson |
| `commerce-app` | `infrastructure`: repositories that save to topics, the fake payment processor, periodic jobs, the subscriptions, and the sales read model with its revenue total<br>`Dependencies`, `Fixtures`, `EventLogger`, `main` | All of the above, Netty, logback |

- **`commerce-core` has no framework or infrastructure.** It can't log, use Ktor, read a repository's implementation or schedule work. It uses coroutines only because its functions suspend and its events are flows. `now()` in `service/Clock.kt` is its only access to the clock.
- **`commerce-http` never sees infrastructure.** Each route makes one service call and converts what it returns to wire types with `toApi`. Where a response needs several aggregates, the service returns a view, such as `CartView`, so lookups and money arithmetic stay out of the HTTP layer. The wire types are separate from the domain ones, so the API can differ from the model.
- **`commerce-messaging` is the seam for a broker.** Logs carry events as objects, and how they're written down is each log's own business, so the in-memory log doesn't write them at all and service tests need no broker. A broker's log only has to pass the same `EventLogContract`.
- **`commerce-app` puts it together.** `Dependencies` is a plain class that builds the repositories and services, taking repositories as default arguments so tests can swap one. It seeds the data from `Fixtures` through the same events as anything else.
- **`SourceRulesTest` checks what the compiler can't**, such as no `var` in the domain and no `unwrap` in main code. See [Build and test](docs/build-and-test.md#architecture-rules).

### Packages follow the business

Within `domain`, `service` and `infrastructure`, packages are grouped by [bounded context](docs/contexts.md), and then by part of the business. So everything about carts is in `domain.sales.cart`, `service.sales.cart` and `infrastructure.sales.cart`. What a context lets the others use is in its `published` package, such as `domain.catalog.published`. What every context shares stays at the layer's root, such as `Money` in `domain` and `eventFlow()` in `service`.

| Context | Package | `domain` | `service` | `infrastructure` |
|---|---|---|---|---|
| Catalog | `catalog.product` | `Product` | | `EventSourcedProductRepository` |
| | `catalog.published` | `ProductId`, `Sku`, `ProductTranslations` | | |
| Inventory | `inventory` | `InventoryItem`, `Reservation` | `InventoryService`, and `Inventory`, which runs steps across products | `EventSourcedInventoryRepository`, `EventSourcedReservationRepository`, `EventSourcedRestockRepository` |
| | `inventory.published` | `ReservationId`, `RestockId`, `InventoryIntegrationEvent` | | |
| Sales | `sales.cart` | `Cart` | `CartService` | `EventSourcedCartRepository` |
| | `sales.checkout` | `Checkout` | `CheckoutService` | `EventSourcedCheckoutRepository` |
| | `sales.order` | `Order` | `ReturnService` | `EventSourcedOrderRepository` |
| | `sales.published` | `OrderId`, `ReturnId`, `CheckoutId`, `SalesIntegrationEvent` | | |
| Payments | `payments` | `PaymentProcessor`, `RefundRepository` | `RefundService` | `FakePaymentProcessor`, `EventSourcedRefundRepository` |
| | `payments.published` | `PaymentsIntegrationEvent` | | |
| Reporting | `reporting` | | `ProductSales`, `ProductSalesReport` | `StoredProductSalesReport` |
| Operations | `operations.deadletter` | `DeadLetter` | | `EventSourcedDeadLetterRepository` |
| Back office | `backoffice` | | `AdminService`, `DeadLetterService` | |
| Every context | the root | `IntegrationEvent` | `ServiceLog`, `DomainEventFeed`, `SubscriptionMonitor`, `MessagingStatus` | `messaging`: `Topics`, `TopicSpecs`, `EventSourcedRepository`, `Subscription`, `TopicServiceLog`, `TopicDomainEventFeed`, and in `commerce-messaging`, `EventLog`, `InMemoryEventLog` and `AggregateLog` |

### How a change travels

```
App.tsx ──HTTP──▶ ShopRouting.kt ──▶ CartService / CheckoutService ──▶ aggregate decides an event
                                                                            │
                                               repository saves it to its topic, such as carts
                                                                            │
                                                                            │
   EventLog.tsx ◀──SSE── EventRouting.kt ◀── DomainEventFeed follows it ◀───┤
                                                                            └──▶ EventLogger (logback)
```

### How far CQRS goes

- **Commands** go through an aggregate that decides what happened, producing an event that's then saved.
- **Queries** read from the repositories and compose read models, such as a cart with its product details, or a product with its availability.
- **Domain events** are saved to a topic for each aggregate, which is where the aggregate is stored, and which the event log in the UI follows.
- **Integration events** carry what one context tells the others. They're published from the saved change that causes them, and delivered by subscriptions, which is how reporting is kept up to date and how returns are [choreographed](docs/processes.md).

Apart from the sales, there's no separate read store: reads and writes share a repository. The sales show what a separate one involves: it's built from events, can be rebuilt, and can lag. Carts are fully event sourced, rebuilt from their events on top of a snapshot, while the other aggregates also keep their current state. [How aggregates are stored](docs/domain.md#how-aggregates-are-stored) has the detail.

Background work, such as expiring reservations, is an ordinary service method that does one run, so it's tested by calling it. `PeriodicJob` in infrastructure provides only the timer, and reports a run that throws as `PeriodicJobFailed` and runs again at its next interval. Every loop that runs for the life of the server, the subscriptions, the logger's consumers, the periodic jobs and the Kafka ownership thread, carries on after a failure, since one that ended would stop its work for good while the server kept serving.

## A purchase, end to end

| Step | Request | Handled by | Events |
|---|---|---|---|
| Open the shop | `GET /products`, `GET /cart/{id}`, `GET /cart/{id}/checkout`, `GET /events` | | |
| Fill the cart | `POST`, `PATCH` or `DELETE` on `/cart/{id}/items` | `CartService`, `Cart` | `CartItemAdded`, `CartItemQuantityUpdated`, `CartItemRemoved` |
| Dismiss product changes | `POST /cart/{id}/items/{productId}/acknowledge` | `CartService`, `Cart` | `CartItemProductVersionChanged` |
| Start a checkout | `POST /cart/{id}/checkout` | `CheckoutService.start` | `StockReserved` per line, `CheckoutStarted`, `CartCheckoutStarted` |
| Pay | `POST /checkout/{id}/complete` | `CheckoutService.complete` | `CheckoutCompletionBegan`, `PaymentAuthorized`, `PaymentCaptured`, `CartCheckedOut`, `OrderPlaced`, `CheckoutCompleted`, then `StockCommitted` when inventory hears of `CheckoutPaid` |
| Cancel | `POST /checkout/{id}/cancel` | `CheckoutService.cancel` | `CheckoutEnded(CANCELLED)`, `StockReleased(REQUESTED)`, `CartCheckoutEnded` |
| Let it expire | none: a sweep runs every 5 seconds | `CheckoutService.expireReservations` | `StockReleased(EXPIRED)`, `CheckoutEnded(EXPIRED)`, then `CartCheckoutEnded` on the cart's next change |
| Return items (admin) | `POST /admin/orders/{id}/returns` | `ReturnService.startReturn`, then `InventoryService`, `RefundService` and `ReturnService` as each hears of the last | `ReturnStarted`, then `StockReturned`, `ReturnRestocked`, `PaymentRefunded`, and `ReturnRefunded` or `ReturnRefundFailed` |

After each action the shop reloads the cart, its checkout and the products, whether or not the action worked. [Checkout](docs/checkout.md) explains each step and why it's ordered as it is.

## Further reading

| Document | Covers |
|---|---|
| [Domain model](docs/domain.md) | Aggregates, decide and apply, always-valid objects, validation, money, products and languages, stock |
| [Bounded contexts](docs/contexts.md) | The contexts, the map between them, the shared kernel and the rule that checks it |
| [Processes across contexts](docs/processes.md) | Orchestration and choreography, topics as the store, subscriptions, what reacts to what, and moving to Kafka or Pulsar |
| [Checkout](docs/checkout.md) | The checkout and its reservation, starting and completing, payment, idempotency, expiry |
| [Returns](docs/returns.md) | Returning items, making every step safe to repeat, resuming, and refusals |
| [Concurrency](docs/concurrency.md) | Why most aggregates are optimistic and a product's stock is locked |
| [Running as a cluster](docs/cluster.md) | Partition ownership, claims and fencing, sending saves to their owner, keeping keys in one partition, and background work across nodes |
| [Errors](docs/errors.md) | `Result` versus exceptions, and how errors pass through the layers |
| [Events, logging and projections](docs/events.md) | How every change reaches a topic, and how topics are logged, streamed over SSE and projected into revenue and sales |
| [HTTP API](docs/http-api.md) | Routes, status codes, `ApiError` and languages |
| [Frontend](docs/frontend.md) | The shop and admin pages, state, errors, the event log, i18n and accessibility |
| [Build and test](docs/build-and-test.md) | How Gradle builds the frontend, the tests, the architecture rules and coverage |
| [Plan](PLAN.md) | Work in progress, what's planned or proposed, what's out of scope, and the known gaps |
