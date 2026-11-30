# Commerce example

This application grew out of a teaching example for Domain Driven Design, event driven design, event sourcing, CQRS, railway oriented programming, and ports and adapters architecture. It is designed to show aspects of these design strategies through its features, without being so large and complicated that it's hard to reason about. Though it is a demonstration application, it is realistic one, not a toy application, with production ready code.

The following concepts are covered:

* Domain Driven Design
* Event-driven architecture
* Ports and adapters aka hexagonal architecture
* Event sourcing
* Command query responsibility separation (CQRS)
* Functional programming
* Railway oriented programming
* Error handing
* Telemetry and logging
* Analytics
* Load testing

## History

Years ago I wanted to write a tutorial website to share the things I've learned during my career. I've done a lot of work over the years for e-commerce businesses, and so that was meant to be the focus. E-commerce is something that we are all very familiar with, but is a complex enough domain to demonstrate features without them being "forced".

## Domain Driven Design

Domain Driven Design is an extremely complex topic which this tutorial will not cover in detail. I highly recommend reading Eric Evans' book in its entirety. It took me several reads to understand it. If you do you will be rewarded. It's had an incredible impact on the industry and can be considered one of those essential tomes.  I will do my best to convey the essential concepts as it relates to this demo, but there's no way to provide the detail that the book provides. 

## Stringly typed

There is an antipattern called "Stringly Typed". It's also known as "primitive obsession". This antipattern occurs when a primitive type like a string is used to represent a more complex value. You can see this pattern in programs when arguments passed from the outer layer of a program, for example, from user input, into the inner layers. Assuming that the programmer did their due diligence and checked the arguments for every function call, this creates a lot of duplicate code. With duplicate code comes the possibility of a programming error. One way of reducing the duplicated code would be some kind of validation function which is called before operating on the value. This is better, but then that function must be called every time you want to operate on the value. An even better way to accomplish this is to create a type to represent the value. This not only makes the meaning of the value self-describing, but it offers a way to ensure that the value it describes is valid. 

## Quick start

The shop runs on Kafka, OpenSearch and SeaweedFS, which Docker starts for you, so you need Java and Docker.

| To | You need |
|---|---|
| Build | A JDK, version 17 or later, which Gradle needs to run. Gradle downloads JDK 21 for the build if it can't find one, and Node for the frontend, so you needn't install either |
| Run `./gradlew check` | Docker, running, since the tests start Kafka, OpenSearch and SeaweedFS in containers. On Linux, your user must be able to use Docker without `sudo`, such as by being in the `docker` group |
| Run the server, one or as a cluster | Docker with Compose, either as Docker's plugin (`docker compose`) or as a command of its own (`docker-compose`), as Homebrew installs it on a Mac, and bash for the scripts, where the bash 3.2 that comes with macOS will do. Compose starts Kafka, OpenSearch, SeaweedFS and the cluster's balancer, so they needn't be installed |

The first build downloads Gradle, the dependencies, Node and perhaps a JDK, so it needs an internet connection and takes a few minutes.

| Task | Description |
|---|---|
| `./start.sh` | Run the server. The shop is at http://localhost:8080/ and the admin page at http://localhost:8080/admin. It starts the broker, OpenSearch and SeaweedFS with `docker compose up -d`, waits for them, and runs `./gradlew :commerce-app:run` with `KAFKA_BOOTSTRAP_SERVERS`, `OPENSEARCH_URL`, and `S3_URL`, `S3_ACCESS_KEY` and `S3_SECRET_KEY` saying where they are. The server refuses to start without them. Everything is saved in the topics, which are kept between starts, and Kafka Streams rebuilds its stores from them when a server starts again. OpenSearch keeps the product search, which has no volume, since it's built again from the products topic whenever it's empty. SeaweedFS keeps the photos' files, in a volume, since nothing else has them. `./reset.sh` starts afresh, and `docker compose down -v` deletes Kafka's data. `COMMERCE_PORT` sets the port, 8080 unless it's set, and the server's metrics are on the port 1000 above it. `--telemetry` also starts Prometheus and Grafana, with a dashboard on http://localhost:3000, as [Telemetry](docs/telemetry.md) explains. See [Running as a cluster](docs/cluster.md). With `COMMERCE_DEBUG_PROBES` set, `kill -5` makes the server write where its coroutines wait, as [Shoppers](docs/shoppers.md#seeing-what-requests-wait-on) explains |
| `./start-cluster.sh` | Run three servers on Kafka, OpenSearch and SeaweedFS, as a cluster, on ports 8081 to 8083 with a balancer in front of them on port 8080, so the shop and admin page are where they always are. Their logs are in `build/cluster`, and Ctrl-C stops them. `--telemetry` starts Prometheus and Grafana too. See [Running as a cluster](docs/cluster.md) |
| `./reset.sh` | Clear the application's topics, consumer groups and search index, and Prometheus' data, for a fresh start. A server never clears them itself, since with several nodes one would delete them from under the others. It refuses while a server is running on port 8080. Kafka's container and volume are kept |
| `./shoppers.sh --target http://localhost:8080` | Send simulated shoppers, and an admin who edits products, to a shop that's running, to watch it at work. `--profile heavy` or `--ramp` turns the traffic up for a stress test, and a report shows how each route kept up. See [Shoppers](docs/shoppers.md) |
| `./bench.sh before=HEAD~1 after=HEAD` | Compare builds or JVM options under the same load: each run starts a fresh cluster, warms it up and sends the same shoppers, and the settings take turns over several rounds, so a difference that every round agrees on can be believed. It deletes the shop's data on each run. See [Shoppers](docs/shoppers.md#comparing-settings) |
| `./gradlew check` | Run every module's tests, the architecture rules and the frontend's tests and type check. The tests of the modules that implement Kafka, OpenSearch and SeaweedFS start them in Docker, so Docker must be running |
| `./gradlew integrationTest` | Run the whole application on every server, every endpoint included, which `check` leaves out. See [Build and test](docs/build-and-test.md#the-integrated-suite) |
| `./gradlew build` | Build the project |

Gradle builds the frontend itself. If you're working on the frontend, [Build and test](docs/build-and-test.md) explains how.

## Design at a glance

Every design choice here has a cost, and a teaching example should be upfront about it. The table gives each decision, why it was made, and what it costs. Each one links to the document that explains it.

| Decision | Why | Cost |
|---|---|---|
| [Objects are always valid](docs/domain.md#objects-are-always-valid). Value objects and aggregates have private constructors and a validating factory that returns a `Result`. | Code that's given a `Sku` or a `Product` can assume it's valid, and never checks again. | Every type needs a factory, and `collect` to report every problem at once. |
| [Aggregates handle commands, then apply events](docs/domain.md#handling-a-command-is-separate-from-applying-its-event). A command returns an event, and `applyEvent` turns it into a new immutable object. | Every change is recorded as it happened, and replaying history uses the same code as a live change. | Two steps for each change. |
| [The core is pure, and the compiler enforces it](#architecture). `domain` and `service` are in a module with no framework, logging or clock. | The business logic can be tested directly, and infrastructure can be swapped. | Wiring is done by hand in `Dependencies`. |
| [Errors are `Result`s, and exceptions are bugs](docs/errors.md). Anything a caller can cause is an error class. | Every failure is in the type, and an exhaustive `when` at each layer means a new error can't be forgotten. | Each service wraps each domain error family. |
| [Nothing logs, everything goes through a broker](docs/events.md). Repositories save their events to topics, which are the store of record, and services report their events and errors to an operations topic. The topics work as Kafka or Pulsar topics would. | The logs, the event log in the UI, the other contexts and the read models all read topics, so nothing is lost when a reader falls behind, and since the broker is behind a port, another could replace Kafka. | More moving parts, and the logs and the UI see a change a moment after it happens. |
| [Any entity's log can be read](docs/domain.md#an-entitys-log). A page beside the admin page shows a product's, attribute's, product family's, showcase's, cart's, checkout's, order's or reservation's events, and the entity as it was after any of them. | You can see that an aggregate is its events, and follow one sale from cart to order. | It reads the entity's events from its topic, from the start of its partition, so it's slow, which is fine for a debugging tool and saves the store a copy. A version is rebuilt by replaying up to it. |
| [A product's history comes from its events](docs/domain.md#products-prices-and-languages). The admin page shows every version of a product and what changed in each, rebuilt with the same code as a live change. | Auditing comes for free, since the events are the history. | Each page of the history replays its own events, on top of the kept version before them. |
| [Returns are choreographed](docs/processes.md). Each context reacts to the others' integration events, which are published from the saved change that causes them, and subscriptions deliver at least once. The log works as a Kafka or Pulsar topic would, so a broker could replace it. Checkout stays orchestrated, so both patterns can be compared. | Nothing coordinates a return, every step is safe to repeat, and a return finishes after a failure or a lost signal. | The flow is spread across contexts, and the admin sees a return finish a moment after asking for it. |
| [A product's variants are a family](docs/domain.md#product-families). Each colour or size is a product of its own, with its own SKU, price and stock, and a family above them lists them with the values they differ by. The shop shows one card and one page for the family. | A cart names exactly what was chosen, and the family can refuse a second product with the same values itself. | Putting a product in a family saves two aggregates, so a product is only in one once both say so. |
| [Product search is a read model in OpenSearch](docs/search.md). Products are found by SKU, name or description, narrowed by their attributes, and listed by name in the reader's language, with those found by SKU or name first, from an index kept up from the products topic. The index only finds IDs, and the services load the products from the catalog. | The catalog's repository stays in the shape that saving needs, the search can be thrown away and built again, and what's shown is never out of date. | A new product takes a moment to be listed, and there's one more server to run. |
| [Sales are a read model that can be rebuilt](docs/events.md#sales-a-read-model-that-can-be-rebuilt). `ProductSales` is folded from what sales publishes, and the admin page can throw it away and build it again. It's counted by a Kafka Streams topology. | It shows that a read model is disposable, and that a transaction can count each sale once. | It can lag the latest order. |
| [A cart shows what changed since each item was added](docs/domain.md#what-changed-since-it-was-added). A cart item records its product's version, and the cart compares that version with the current one. The shopper can dismiss the changes, which records the version they were shown. | Changes are worked out from history rather than stored, so nothing has to react when a product is edited. | Every cart read reads one past version per changed item, which the repository keeps a copy of for each edit. |
| [Every cart is a guest cart](docs/domain.md#guest-carts-and-how-they-expire). The server makes a cart with a random ID, which the browser keeps, and a cart left for 30 days expires and is removed from the store. | Each shopper has their own cart without users or sign-in, and abandoned carts don't pile up. | Anyone who learns a cart's ID can change it, a shopper who clears their browser's storage loses their cart, and the carts topic still keeps every cart ever made. |
| [Adding to a cart holds nothing](docs/checkout.md#adding-to-a-cart-holds-nothing). Stock is only reserved when a checkout starts. | Abandoned carts can't lock up inventory. | A shopper can find out at checkout that an item has sold out. |
| [A checkout holds the cart and fixes its prices](docs/checkout.md#the-checkout-holds-the-cart). A `Checkout` aggregate in sales owns the prices and decides what can happen, and inventory only holds stock for it. | Cart, checkout and inventory share no transaction, so the hold keeps them from disagreeing. Nothing after payment can fail for a business reason, so no payment needs undoing. | Starting writes to inventory and the checkout separately, so a crash between them strands stock until it expires. |
| [Bounded contexts, with the boundaries checked](docs/contexts.md). Catalog, inventory, sales and payments are each a package, and use only what the others put in their `published` packages, which `SourceRulesTest` checks. | Inventory and the catalog know nothing of sales, so sales can change without them. | Services still cross contexts directly, and the shared kernel ties orders to the catalog's types. |
| [Expiry is logical first and physical later](docs/checkout.md#expiry-is-logical-first-and-physical-later). Reads treat a checkout and its stock as expired from `expiresAt`, and a sweep catches the records up. | Correctness never depends on a timer firing on time. | Expiry is checked in several places. |
| [Optimistic locking for most aggregates, a lock for each product's stock](docs/concurrency.md). | Conflicts on a cart or checkout are rare, while many checkouts hold one popular product at once and it must never oversell. | Changes to one product's stock wait their turn. |
| [Long lists come in pages](docs/http-api.md#long-lists-come-in-pages). Products and orders are read a page at a time, each page starting after the last item's place rather than after a count of items. | A list can grow without the server or the browser holding all of it, and an item added meanwhile isn't shown twice or skipped. | Products are listed from a search that can be a moment behind the catalog, and a reload of the orders reads again every page that was showing. |
| [The server is the source of truth](docs/frontend.md#the-server-is-the-source-of-truth). The client reloads after every action and does no money arithmetic. | One simple path for state, with no predictions to get wrong. | Extra requests. |

## Architecture

### Modules and layers

Layering rules tend to erode when the only thing holding them up is convention. Sooner or later someone imports a repository into a route because it's the quickest fix. So the application is split into Gradle modules, and each layer can only use what its build file declares. If a layer reaches for something it shouldn't, the build fails.

| Module | Packages | Depends on |
|---|---|---|
| `commerce-validation` | `validation`: validation functions and their errors | `kotlin-result` |
| `commerce-core` | `domain`: aggregates, events, errors, and repository and payment interfaces<br>`service`: `CartService`, `CheckoutService`, `AdminService` | `commerce-validation`, `kotlin-result`, coroutines |
| `commerce-messaging` | `infrastructure.messaging`: the broker-neutral port, `EventLog` and `EventConsumer`, and what runs on it: `Topics`, the subscriptions, dead letters and `TopicServiceLog`. Its test fixtures hold `EventLogContract`, which every log must pass | `commerce-core`, Jackson |
| `commerce-avro` | `infrastructure.avro`: events and stored state as Avro, from the IDL in `src/main/avro`, with each schema's history and `AvroCodec` | `commerce-messaging`, Avro |
| `commerce-fakepayments` | `infrastructure.payments.fake`: `FakeProcessorRules`, how the fake payment processor answers each call, from the `PaymentRecords` its processor keeps | `commerce-core`, `commerce-avro` |
| `commerce-kafka` | `infrastructure.messaging.kafka`: `KafkaTopics`, a `KafkaEventLog` for each topic, `StreamsAggregates`, which runs the aggregates that have moved to Kafka Streams as commands, so far every aggregate, a `StreamsXRepository` for each, such as `StreamsCartRepository`, and `StreamsPaymentProcessor`, the fake payment processor answering its calls through Streams, which `Dependencies` builds on it, and `StreamsProductSalesReport`, the sales report on Kafka Streams. Its test fixtures hold `TestLogs`, which gives a test its own topics and the aggregates' topology | `commerce-messaging`, `commerce-avro`, `commerce-fakepayments`, Kafka, Kafka Streams |
| `commerce-search` | `infrastructure.search`: the `SearchIndex` port, where read models keep documents to be searched, and `SearchText`, which every index reads text with. Its test fixtures hold `SearchIndexContract`, which every index must pass | coroutines |
| `commerce-opensearch` | `infrastructure.search.opensearch`: `OpenSearchIndex`, the search index on OpenSearch, spoken to over its REST API, which `OPENSEARCH_URL` locates. Its test fixtures hold `OpenSearchTestServer` | `commerce-search`, Jackson |
| `commerce-s3` | `infrastructure.catalog.photo.s3`: `S3PhotoStore`, where photos' files are kept, on SeaweedFS or any store that speaks S3, signing its own requests, which `S3_URL` locates. Its test fixtures hold `S3TestServer` | `commerce-core` |
| `commerce-http` | `http`: routes and serialization<br>`api`: wire types and domain-to-wire mapping<br>the React frontend's build | `commerce-core`, Ktor, Jackson |
| `commerce-infrastructure` | `infrastructure`: periodic jobs, and `IndexedProductSearch`, which keeps products in a search index | `commerce-messaging`, `commerce-search` |
| `commerce-shoppers` | `shoppers`: simulated shoppers and an admin who use the shop over HTTP, for a demo or a stress test, and the report of how it kept up | `commerce-http`, for its wire types, Ktor's client |
| `commerce-seed` | `seed`: `Seeder`, which seeds the shop through the repositories, and what it seeds, `Fixtures` and `Catalog`, with the placeholder photos it draws | `commerce-infrastructure`, Jackson |
| `commerce-app` | `Dependencies`, `EventLogger`, `main`, and the integrated suite, which tests them all together on every server | All of the above, Netty, logback, Jackson |

The most important module is `commerce-core`, because it holds the business logic, and it has no framework or infrastructure at all. It can't log, use Ktor, see how a repository is implemented or schedule work. It only uses coroutines because its functions suspend and its events are flows. The one place it reads the clock is `now()` in `service/Clock.kt`.

`commerce-http` never sees infrastructure either. Each route makes one service call and converts the result to wire types with `toApi`. When a response needs several aggregates, the service puts them together in a view, such as `CartView`, so lookups and money arithmetic stay out of the HTTP layer. The wire types are separate from the domain types, so the API is free to differ from the model.

`commerce-messaging` is where a broker plugs in. Logs carry events as objects, and how they get written down is up to each log, so the services and handlers never see a broker's format. A broker's log has to pass `EventLogContract`, as Kafka's does. What runs on the logs is here too, beside the port: `Topics`, the subscriptions and their dead letters, and `TopicServiceLog`. So everything that reads and writes the topics is in one place, and none of it sees a broker.

`commerce-infrastructure` holds the product search and the periodic jobs. It doesn't know about Kafka or OpenSearch either, only the ports, and its tests mock them. In fact only the module that implements a server tests on it: the repositories are tested on Kafka in `commerce-kafka`, and everything else against mocks of the ports it takes, as [Build and test](docs/build-and-test.md#against-mocks) explains.

`commerce-seed` holds the data the shop starts with, and the `Seeder` that saves it. Its `seedShop` seeds the data it's given, which a node does once its server has started, through the repositories and with the same events as anything else: the 12 products in `Fixtures` for tests, and a running server adds the few hundred in `catalog.json`, read by `Catalog`, so that search has something to find. Seeding is a job of its own, so it's kept out of the wiring.

`commerce-app` puts it all together, and it's the only module that chooses Kafka, OpenSearch and the photo store. `Dependencies` is a plain class that builds the repositories and services. It takes the repositories as default arguments, so a test can swap one out. `main` builds a `Seeder` on the repositories it holds. Its integrated suite tests the parts together, on every server, as a node runs them, but only their green paths: a request that succeeds for every endpoint, starting again and a cluster, among others. Every edge case is tested in the layer it belongs to.

There are some rules the compiler can't check, such as no `var` in the domain and no `unwrap` in main code. `SourceRulesTest` checks those, as [Build and test](docs/build-and-test.md#architecture-rules) explains.

### Packages follow the business

If you want to find the code for carts, you shouldn't have to look through one package of models, another of services and a third of repositories. Within `domain` and `service`, packages are grouped by [bounded context](docs/contexts.md) first, and then by part of the business. So everything about carts is in `domain.sales.cart` and `service.sales.cart`. What a context lets the others use is in its `published` package, such as `domain.catalog.published`. What every context shares stays at the layer's root, such as `Money` in `domain` and `ServiceLog` in `service`.

| Context | Package | `domain` | `service` | `infrastructure` |
|---|---|---|---|---|
| Catalog | `catalog.product`, `catalog.attribute`, `catalog.family`, `catalog.showcase` | `Product`, `Attribute`, `ProductFamily`, `Showcase` | | `StreamsProductRepository`, `StreamsAttributeRepository`, `StreamsProductFamilyRepository`, `StreamsShowcaseRepository`, and `IndexedProductSearch` in `catalog.search` |
| | `catalog.published` | `ProductId`, `Sku`, `ProductTranslations`, `PhotoId` | | |
| Inventory | `inventory` | `InventoryItem`, `Reservation` | `InventoryService`, and `Inventory`, which runs steps across products | `StreamsInventoryRepository`, `StreamsReservationRepository`, `StreamsRestockRepository` |
| | `inventory.published` | `ReservationId`, `RestockId`, `InventoryIntegrationEvent` | | |
| Sales | `sales.cart` | `Cart` | `CartService` | `StreamsCartRepository` |
| | `sales.checkout` | `Checkout` | `CheckoutService` | `StreamsCheckoutRepository` |
| | `sales.order` | `Order` | `ReturnService` | `StreamsOrderRepository` |
| | `sales.published` | `OrderId`, `ReturnId`, `CheckoutId`, `SalesIntegrationEvent` | | |
| Payments | `payments` | `PaymentProcessor`, `RefundRepository` | `RefundService` | `StreamsPaymentProcessor`, following `FakeProcessorRules`, and `StreamsRefundRepository` |
| | `payments.published` | `PaymentsIntegrationEvent` | | |
| Reporting | `reporting` | | `ProductSales`, `ProductSalesReport` | `StreamsProductSalesReport` |
| Operations | `operations.deadletter` | `DeadLetter` | | `StreamsDeadLetterRepository` |
| Back office | `backoffice` | | `AdminService`, `DeadLetterService` | |
| Every context | the root | `IntegrationEvent` | `ServiceLog`, `DomainEventFeed`, `SubscriptionMonitor`, `MessagingStatus` | `messaging`, in `commerce-messaging`: `Topics`, `TopicSpecs`, `EventLog`, `Subscription`, `TopicServiceLog`, `TopicDomainEventFeed` |

### How a change travels

Let's follow a single change, such as a shopper adding an item to their cart, from the browser to the log.

```
App.tsx ──HTTP──▶ ShopRouting.kt ──▶ CartService / CheckoutService ──▶ aggregate handles a command
                                                                            │
                                               repository saves it to its topic, such as carts
                                                                            │
                                                                            │
   EventLog.tsx ◀──SSE── EventRouting.kt ◀── DomainEventFeed follows it ◀───┤
                                                                            └──▶ EventLogger (logback)
```

Every record the change leads to carries the request's correlation ID in a header, including what other contexts do because of it, and the response sends it back as `X-Correlation-ID`, so one request can be followed through every topic. See [Following a request](docs/processes.md#following-a-request).

### How far CQRS goes

CQRS can mean anything from separate method names to separate databases. Here it's kept light.

A command goes to an aggregate, which handles it and gives back an event or an error, and then the event is saved. A query reads from the repositories and puts together a read model, such as a cart with its product details, or a product with how many are in stock. Domain events are saved to one topic per aggregate. That topic is where the aggregate is stored, and it's what the event log in the UI follows. Integration events are what one context tells the others. They're published from the saved change that causes them and delivered by subscriptions, which is how reporting stays up to date and how returns are [choreographed](docs/processes.md).

The repositories and the sales report are in `commerce-kafka`, in `infrastructure.messaging.kafka`, beside the Kafka Streams topologies they save and count through, rather than in each context's package, since they're how one broker keeps the aggregates.

Apart from the sales and the product search, there's no separate read store, so reads and writes share a repository. Those two are there to show what a separate read store involves: it's built from events, it can be rebuilt, and it can fall behind. The search goes further, and keeps its read model in another kind of store, [OpenSearch](docs/search.md). Every aggregate is saved as commands on Kafka Streams, which keeps each one's current state. The details are in [How aggregates are stored](docs/domain.md#how-aggregates-are-stored).

Background work, such as expiring reservations, is an ordinary service method that does one run. That way a test can simply call it. `PeriodicJob` in infrastructure only provides the timer. If a run throws, it reports `PeriodicJobFailed` and tries again at the next interval. In fact every loop that lives as long as the server keeps going after a failure: the subscriptions, the logger's consumers, the periodic jobs and the Kafka ownership thread. If one of them stopped, its work would stop for good while the server carried on serving as if nothing was wrong.

## A purchase, end to end

Here's what happens as a shopper goes from opening the shop to paying, and what the admin does when something comes back.

| Step | Request | Handled by | Events |
|---|---|---|---|
| Open the shop | `GET /products`, `GET /cart/{id}`, `GET /cart/{id}/checkout`, `GET /events`, and `POST /carts` the first time | `CartService.createCart` the first time | `CartCreated` the first time |
| Fill the cart | `POST`, `PATCH` or `DELETE` on `/cart/{id}/items` | `CartService`, `Cart` | `CartItemAdded`, `CartItemQuantityUpdated`, `CartItemRemoved` |
| Dismiss product changes | `POST /cart/{id}/items/{productId}/acknowledge` | `CartService`, `Cart` | `CartItemProductVersionChanged` |
| Start a checkout | `POST /cart/{id}/checkout` | `CheckoutService.start` | `StockReserved` per line, `CheckoutStarted`, `CartCheckoutStarted` |
| Pay | `POST /checkout/{id}/complete` | `CheckoutService.complete` | `CheckoutCompletionBegan`, `PaymentAuthorized`, `PaymentCaptured`, `CartCheckedOut`, `OrderPlaced`, `CheckoutCompleted`, then `StockCommitted` when inventory hears of `CheckoutPaid` |
| Cancel | `POST /checkout/{id}/cancel` | `CheckoutService.cancel` | `CheckoutEnded(CANCELLED)`, `StockReleased(REQUESTED)`, `CartCheckoutEnded` |
| Let it expire | none: a sweep runs every 5 seconds | `CheckoutService.expireReservations` | `StockReleased(EXPIRED)`, `CheckoutEnded(EXPIRED)`, then `CartCheckoutEnded` on the cart's next change |
| Leave the cart | none: a sweep runs every hour, and reaps a cart left for 30 days | `CartService.expireCarts` | `CartExpired` |
| Return items (admin) | `POST /admin/orders/{id}/returns` | `ReturnService.startReturn`, then `InventoryService`, `RefundService` and `ReturnService` as each hears of the last | `ReturnStarted`, then `StockReturned`, `ReturnRestocked`, `PaymentRefunded`, and `ReturnRefunded` or `ReturnRefundFailed` |

After each action the shop reloads the cart, its checkout and the products, whether the action worked or not. Why the steps happen in this order is covered in [Checkout](docs/checkout.md).

## Further reading

Each part of the design has its own document. If you're new to the code, the domain model is a good place to start.

| Document | Covers |
|---|---|
| [Domain model](docs/domain.md) | Aggregates, commands and events, always-valid objects, validation, money, products and languages, photos, stock |
| [Bounded contexts](docs/contexts.md) | The contexts, the map between them, the shared kernel and the rule that checks it |
| [Processes across contexts](docs/processes.md) | Orchestration and choreography, topics as the store, subscriptions, what reacts to what, how a save works on Kafka Streams, and moving to Pulsar |
| [Checkout](docs/checkout.md) | The checkout and its reservation, starting and completing, payment, idempotency, expiry |
| [Returns](docs/returns.md) | Returning items, making every step safe to repeat, resuming, and refusals |
| [Concurrency](docs/concurrency.md) | Why most aggregates are optimistic and a product's stock is locked |
| [Running as a cluster](docs/cluster.md) | Partitions, how any node saves anything through Kafka Streams, keeping keys in one partition, seeding, and background work across nodes |
| [Errors](docs/errors.md) | `Result` versus exceptions, and how errors pass through the layers |
| [Events, logging and projections](docs/events.md) | How every change reaches a topic, and how topics are logged, streamed over SSE and projected into revenue and sales |
| [Product search](docs/search.md) | The search as a read model, matching and ordering by name in each language, narrowing by attributes with a count for each value, its two indexes, and building it again |
| [HTTP API](docs/http-api.md) | Routes, status codes, `ApiError` and languages |
| [Frontend](docs/frontend.md) | The shop and admin pages, state, errors, the event and entity logs, i18n and accessibility |
| [Shoppers](docs/shoppers.md) | Simulated shoppers and an admin for a demo or a stress test, the traffic they send, and reading their report |
| [Telemetry](docs/telemetry.md) | Each server's metrics, Prometheus and the Grafana dashboard, which labels to use, and the test that keeps the dashboard honest |
| [Build and test](docs/build-and-test.md) | How Gradle builds the frontend, the tests, the architecture rules and coverage |
| [Plan](PLAN.md) | Work in progress, what's planned or proposed, what's out of scope, and the known gaps |
