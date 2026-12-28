# Commerce example

This application grew out of a teaching example for Domain Driven Design, event driven design, event sourcing, CQRS, railway oriented programming, and ports and adapters architecture. It is designed to show aspects of these design strategies through its features, without being so large and complicated that it's hard to reason about. Though it is a demonstration application, it is realistic one, not a toy application, with production ready code.

The following concepts are covered, and [Concepts](#concepts) gives the design decisions that show each one:

* [Domain Driven Design](#domain-driven-design)
* [Event-driven architecture](#event-driven-architecture)
* [Ports and adapters, also known as hexagonal architecture](#ports-and-adapters)
* [Event sourcing](#event-sourcing)
* [Command query responsibility segregation (CQRS)](#command-query-responsibility-segregation-cqrs)
* [Functional programming and error handling](#functional-programming-and-error-handling), including parse, don't validate, and railway oriented programming
* [Consistency without distributed transactions](#consistency-without-distributed-transactions), including orchestration and choreography
* [Telemetry and logging](#telemetry-and-logging)
* [Analytics](#analytics)
* [Load testing](#load-testing)

## History

Years ago I wanted to write a tutorial website to share the things I've learned during my career. I've done a lot of work over the years for e-commerce businesses, and so that was meant to be the focus. E-commerce is something that we are all very familiar with, but is a complex enough domain to demonstrate features without them being "forced".

I used AI extensively in developing this application. It really shows in the docs, which are a but hard to read 

## Quick start

The shop runs on Kafka, OpenSearch and SeaweedFS, which Docker starts for you, so you need Java and Docker.

| To | You need |
|---|---|
| Build | A JDK, version 17 or later, which Gradle needs to run. Gradle downloads JDK 21 for the build if it can't find one, and Node for the frontend, so you needn't install either |
| Run `./gradlew check` | Docker, running, since the tests start Kafka, OpenSearch and SeaweedFS in containers. On Linux, your user must be able to use Docker without `sudo`, such as by being in the `docker` group |
| Run the server, one or as a cluster | Docker with Compose, either as Docker's plugin (`docker compose`) or as a command of its own (`docker-compose`), as Homebrew installs it on a Mac, and bash for the scripts, where the bash 3.2 that comes with macOS will do. Compose starts Kafka, OpenSearch, SeaweedFS, Keycloak and the cluster's balancer, so they needn't be installed |

The first build downloads Gradle, the dependencies, Node and perhaps a JDK, so it needs an internet connection and takes a few minutes.

| Task | Description |
|---|---|
| `./start.sh` | Run the server. The shop is at http://localhost:8080/ and the admin page at http://localhost:8080/admin. It starts the broker, OpenSearch, SeaweedFS and Keycloak with `docker compose up -d`, waits for them, and runs `./gradlew :commerce-app:run` with `KAFKA_BOOTSTRAP_SERVERS`, `OPENSEARCH_URL`, and `S3_URL`, `S3_ACCESS_KEY` and `S3_SECRET_KEY` saying where they are. It also sets `COMMERCE_SESSION_KEY`, which seals shoppers' and admins' sessions, to a random key unless you've set it, as [Sessions](docs/design/identity.md#sessions-are-sealed-cookies) explains, and `KEYCLOAK_URL`, `KEYCLOAK_CLIENT_SECRET` and `COMMERCE_URL`, which say where admins sign in and where Keycloak sends them back to. The server refuses to start without them. Everything is saved in the topics, which are kept between starts, and Kafka Streams rebuilds its stores from them when a server starts again. OpenSearch keeps the product search and the index of records, which have no volume, since each is built again from the topics whenever it's empty. SeaweedFS keeps the photos' files, in a volume, since nothing else has them. Keycloak, on http://localhost:8180, holds the `commerce` realm that admins sign in to, imported from `keycloak/commerce-realm.json`. The admin page asks you to sign in, as `admin` with the password `admin`, and the shop's "Sign in" signs a shopper in, as `shopper` with the password `shopper`, as [Signing in](docs/design/identity.md#signing-in) explains. `./reset.sh` starts afresh, and `docker compose down -v` deletes Kafka's data. `COMMERCE_PORT` sets the port, 8080 unless it's set, and the server's metrics are on the port 1000 above it. `--telemetry` also starts Prometheus and Grafana, with a dashboard on http://localhost:3000, as [Telemetry](docs/operating/telemetry.md) explains. See [Running as a cluster](docs/operating/cluster.md). With `COMMERCE_DEBUG_PROBES` set, `kill -5` makes the server write where its coroutines wait, as [Shoppers](docs/operating/shoppers.md#seeing-what-requests-wait-on) explains |
| `./start-cluster.sh` | Run three servers on Kafka, OpenSearch and SeaweedFS, as a cluster, on ports 8081 to 8083 with a balancer in front of them on port 8080, so the shop and admin page are where they always are. Their logs are in `build/cluster`, and Ctrl-C stops them. `--telemetry` starts Prometheus and Grafana too. See [Running as a cluster](docs/operating/cluster.md) |
| `./reset.sh` | Clear the application's topics, consumer groups and search index, and Prometheus' data, for a fresh start. A server never clears them itself, since with several nodes one would delete them from under the others. It refuses while a server is running on port 8080. Kafka's container and volume are kept |
| `./shoppers.sh --target http://localhost:8080` | Send simulated shoppers, and an admin who edits products, to a shop that's running, to watch it at work. `--profile heavy` or `--ramp` turns the traffic up for a stress test, and a report shows how each route kept up. See [Shoppers](docs/operating/shoppers.md) |
| `./bench.sh before=HEAD~1 after=HEAD` | Compare builds or JVM options under the same load: each run starts a fresh cluster, warms it up and sends the same shoppers, and the settings take turns over several rounds, so a difference that every round agrees on can be believed. It deletes the shop's data on each run. See [Shoppers](docs/operating/shoppers.md#comparing-settings) |
| `./gradlew check` | Run every module's tests, the architecture rules and the frontend's tests and type check. The tests of the modules that implement Kafka, OpenSearch and SeaweedFS start them in Docker, so Docker must be running |
| `./gradlew integrationTest` | Run the whole application on every server, every endpoint included, which `check` leaves out. See [Build and test](docs/operating/build-and-test.md#the-integrated-suite) |
| `./gradlew build` | Build the project |
| `./gradlew serveDocs` | Write the API docs from the code's KDoc to `build/dokka/html`, and serve them on http://localhost:8000 until you press Ctrl-C. `./gradlew dokkaGenerate` only writes them. See [Build and test](docs/operating/build-and-test.md#api-docs) |

Gradle builds the frontend itself. If you're working on the frontend, [Build and test](docs/operating/build-and-test.md) explains how.

## Concepts

Every design choice here has a cost, and a teaching example should be upfront about it. Each concept below says how it shows up in the shop, then gives the decisions that show it: why each was made, and what it costs. Each decision links to the document that explains it. None of this needs Kafka, OpenSearch or SeaweedFS to make sense. They're how the application keeps its topics, its search and its photos, and each has a document of its own.

### Domain Driven Design

The business is split into four bounded contexts, the catalog, inventory, sales and payments, and the code is organised around them rather than around technical layers. Within a context, the model is made of aggregates, each of which guards its own rules and is changed only through its commands.

| Decision | Why | Cost |
|---|---|---|
| [Bounded contexts, with the boundaries checked](docs/design/contexts.md). Catalog, inventory, sales and payments are each a package, and use only what the others put in their `published` packages, which `SourceRulesTest` checks. | Inventory and the catalog know nothing of sales, so sales can change without them. | Services still cross contexts directly, and the shared kernel ties orders to the catalog's types. |
| [Packages follow the business](#packages-follow-the-business). Within `domain` and `service`, packages are grouped by context, then by part of the business, such as `domain.sales.cart`. | Everything about carts is in one place, rather than spread over packages of models, services and repositories. | What a context needs from its infrastructure, such as its repositories, sits beside the broker that implements it instead. |
| [A product's variants are a family](docs/design/domain.md#product-families). Each colour or size is a product of its own, with its own SKU, price and stock, and a family above them lists them with the values they differ by. The shop shows one card and one page for the family. | A cart names exactly what was chosen, and the family can refuse a second product with the same values itself. | Putting a product in a family saves two aggregates, so a product is only in one once both say so. |
| [A cart belongs to a shopper](docs/design/domain.md#shoppers-and-their-carts), who's found from their session. A visitor's first item makes them an anonymous shopper, with a session in a sealed cookie, and a cart left for 30 days [expires](docs/design/domain.md#how-carts-expire) and is removed from the store, with its shopper if they're [anonymous](docs/design/domain.md#shoppers-leave). | Each shopper has their own cart before anyone signs in, nobody else can use it, and abandoned carts and their shoppers don't pile up. | A shopper who clears their cookies without signing in loses their cart, and the carts topic still keeps every cart ever made. |
| [Identity is a generic subdomain](docs/design/identity.md). Admins and shoppers sign in to an OpenID Connect provider, Keycloak, and the shop only learns an opaque ID and whether they're an admin. A shopper who signs in with a cart has it [moved to their account](docs/design/domain.md#signing-in-with-a-cart), and merged with the one there. | The shop doesn't build what every shop needs, and people's details never reach the topics, which keep everything for good. | One more server to run, and sessions that live in sealed cookies, which can't be ended early. |

### Event-driven architecture

Everything the application does is written to a topic, and everything that needs to know about it reads the topic: the other contexts, the read models, the logs and the event log in the UI. A context tells the others what happened with integration events, a small public set kept apart from its own domain events.

| Decision | Why | Cost |
|---|---|---|
| [Everything goes through a topic](docs/design/events.md). Repositories save their events to topics, which are the store of record, and readers each read at their own pace. | Nothing is lost when a reader falls behind or restarts, and a new reader can start from the beginning. | More moving parts, and readers see a change a moment after it happens. |
| [Integration events are published with the change that causes them](docs/design/processes.md#telling-other-contexts). The save that records a paid checkout also tells inventory, in the same transaction. | There's no gap between saving and publishing, so an event is published once, and only for a change that was saved. | An event has to carry everything its integration event needs, since the integration event is made from it alone. |

### Ports and adapters

The business logic sits in the middle, and everything it needs from outside, such as saving, searching or taking a payment, is a port it defines. Adapters implement the ports, and only `commerce-app` chooses which.

| Decision | Why | Cost |
|---|---|---|
| [The core is pure, and the compiler enforces it](#architecture). `domain` and `service` are in a module with no framework, logging or clock. | The business logic can be tested directly, and infrastructure can be swapped. | Wiring is done by hand in `Dependencies`. |
| [The broker, the search index and the photo store are behind ports](docs/infrastructure/kafka.md#staying-broker-neutral). Services and handlers see `EventLog`, `SearchIndex` and `PhotoStore`, never Kafka, OpenSearch or S3, and a contract test holds every implementation to the same rules. | Everything above the ports is tested against mocks, and another broker or index could replace these. | Each port has one implementation, so its shape may still lean on that one ([#66](PLAN.md#66-the-log-and-the-search-index-each-have-one-implementation-behind-a-port)). |

### Event sourcing

Every aggregate is its events. A change is recorded as the event that describes it, the events are kept for good, and the aggregate at any point is what replaying them gives. Its current state is kept beside them, so reading one never has to replay.

| Decision | Why | Cost |
|---|---|---|
| [Aggregates handle commands, then apply events](docs/design/domain.md#handling-a-command-is-separate-from-applying-its-event). A command returns an event, and `applyEvent` turns it into a new immutable object. | Every change is recorded as it happened, and replaying history uses the same code as a live change. | Two steps for each change. |
| [Any entity's log can be read](docs/design/domain.md#an-entitys-log). A page beside the admin page shows a product's, attribute's, product family's, showcase's, cart's, checkout's, order's or reservation's events, and the entity as it was after any of them. | You can see that an aggregate is its events, and follow one sale from cart to order. | It reads the entity's events from its topic, from the start, so it's slow, which is fine for a debugging tool and saves the store a copy. A version is rebuilt by replaying up to it. |
| [A product's history comes from its events](docs/design/domain.md#products-prices-and-languages). The admin page shows every version of a product and what changed in each, rebuilt with the same code as a live change. | Auditing comes for free, since the events are the history. | Each page of the history replays its own events, on top of the kept version before them. |
| [A cart shows what changed since each item was added](docs/design/domain.md#what-changed-since-it-was-added). A cart item records its product's version, and the cart compares that version with the current one. The shopper can dismiss the changes, which records the version they were shown. | Changes are worked out from history rather than stored, so nothing has to react when a product is edited. | Every cart read reads one past version per changed item, which the repository keeps a copy of for each edit. |

### Command query responsibility segregation (CQRS)

CQRS can mean anything from separate method names to separate databases. Here it's kept light: commands go to aggregates, and most queries read the same repositories and put a view together. The product search and the sales report go further, with read models of their own, to show what that involves. They're built from events, they can be rebuilt, and they can fall behind.

| Decision | Why | Cost |
|---|---|---|
| [Product search is a read model](docs/design/search.md). Products are found by SKU, name or description, narrowed by their attributes, and listed by name in the reader's language, with those found by SKU or name first, from an index kept up from the products topic. The index only finds IDs, and the services load the products from the catalog. | The catalog's repository stays in the shape that saving needs, the search can be thrown away and built again, and what's shown is never out of date. | A new product takes a moment to be listed, and there's one more server to run. |
| [Long lists come in pages](docs/design/http-api.md#long-lists-come-in-pages). Products and orders are read a page at a time, each page starting after the last item's place rather than after a count of items. | A list can grow without the server or the browser holding all of it, and an item added meanwhile isn't shown twice or skipped. | Products are listed from a search that can be a moment behind the catalog, and a reload of the orders reads again every page that was showing. |

The sales report is the other read model, under [Analytics](#analytics).

### Functional programming and error handling

The domain is immutable, and its functions are pure: they're given the time and everything else they need, and return a result rather than changing anything. Input is parsed once, at the edge, into types that can only hold valid values, rather than checked again wherever it's used. Failures are values too. Each step returns a `Result`, and steps are chained so that the first error carries through to the end, which is railway oriented programming.

| Decision | Why | Cost |
|---|---|---|
| [Objects are always valid](docs/design/domain.md#objects-are-always-valid). Value objects and aggregates have private constructors and a validating factory that returns a `Result`. | Code that's given a `Sku` or a `Product` can assume it's valid, and never checks again. | Every type needs a factory, and `collect` to report every problem at once. |
| [Errors are `Result`s, and exceptions are bugs](docs/design/errors.md). Anything a caller can cause is an error class. | Every failure is in the type, and an exhaustive `when` at each layer means a new error can't be forgotten. | Each service wraps each domain error family. |
| [Time is passed in](docs/design/domain.md#time-is-passed-in). Domain methods take an `Instant`, and only `now()` in `service/Clock.kt` reads the clock. | A test can say it's ten minutes later and check that a checkout has expired. | Every command takes a time, and every service a clock. |

### Consistency without distributed transactions

Buying a cart touches sales, inventory and payments, and no transaction covers all three. Each aggregate is consistent on its own, and anything that spans aggregates is a process of separate saves. There are two ways to run one. Orchestration has one service call each context in turn, which suits a checkout, where the shopper is waiting for the answer. Choreography has each context react to the others' events, which suits a return, where nobody is waiting. The shop uses both, so they can be compared.

| Decision | Why | Cost |
|---|---|---|
| [Checkout is orchestrated, and returns are choreographed](docs/design/processes.md). `CheckoutService` drives a checkout. A return has no driver: each context reacts to the others' integration events, which subscriptions deliver at least once. | The shopper gets an answer straight away, and nothing coordinates a return, every step of which is safe to repeat, so it finishes after a failure or a lost signal. | A return's flow is spread across contexts, and the admin sees it finish a moment after asking for it. |
| [A checkout holds the cart and fixes its prices](docs/design/checkout.md#the-checkout-holds-the-cart). A `Checkout` aggregate in sales owns the prices and decides what can happen, and inventory only holds stock for it. | Cart, checkout and inventory share no transaction, so the hold keeps them from disagreeing. Nothing after payment can fail for a business reason, so no payment needs undoing. | Starting writes to inventory and the checkout separately, so a crash between them strands stock until it expires. |
| [Adding to a cart holds nothing](docs/design/checkout.md#adding-to-a-cart-holds-nothing). Stock is only reserved when a checkout starts. | Abandoned carts can't lock up inventory. | A shopper can find out at checkout that an item has sold out. |
| [Expiry is logical first and physical later](docs/design/checkout.md#expiry-is-logical-first-and-physical-later). Reads treat a checkout and its stock as expired from `expiresAt`, and a sweep catches the records up. | Correctness never depends on a timer firing on time. | Expiry is checked in several places. |
| [Optimistic locking for most aggregates, one change at a time for each product's stock](docs/design/concurrency.md). | Conflicts on a cart or checkout are rare, while many checkouts hold one popular product at once and it must never oversell. | Changes to one product's stock wait their turn. |
| [The server is the source of truth](docs/design/frontend.md#the-server-is-the-source-of-truth). The client reloads after every action and does no money arithmetic. | One simple path for state, with no predictions to get wrong. | Extra requests. |

### Telemetry and logging

Application code doesn't log. Services report their own events, and every error they return, to an operations topic, and a logger reads every topic and writes it out. Each server also publishes metrics, so eventual consistency is something you can watch.

| Decision | Why | Cost |
|---|---|---|
| [Nothing logs](docs/design/events.md#logging). `EventLogger` reads every topic as a consumer group and writes each record as JSON. | The logs show exactly what was saved, and the domain and services stay free of logging. | The logs see a change a moment after it happens, and topics are logged side by side rather than in one order. |
| [Every record carries its request's correlation ID](docs/design/processes.md#following-a-request). It rides in the coroutine context and goes in a header on everything a request writes, including what other contexts do because of it. | One request can be followed through every topic and context, and the client can choose the ID before it sends. | An index of every record has to be kept to find it, as the next row says. |
| [Every record says who acted](docs/design/processes.md#who-acted). The shopper, admin or process that started the work goes in a header beside the correlation ID, carried through subscriptions and replays, with the subscription or job that wrote it. | The logs, the event log and an entity's history say who made each change, even one a process made for them later. | An ID is all it holds, so naming a person means asking the identity provider. |
| [Every record can be found by the work it was written for](docs/design/processes.md#finding-what-a-request-did). A consumer group writes every topic's records to an index on OpenSearch, which the admin's records page searches by correlation ID or by actor. | A shopper who quotes a request's ID can be told everything it led to, across every context, and everything done for them across their visits. | One more index to keep, which is a moment behind the topics, and built again from them when it's new. |
| [Each server publishes metrics](docs/operating/telemetry.md), which Prometheus collects and a Grafana dashboard shows, including how far each subscription and read model is behind. | You can see why a route is slow, and watch a return or a sale settle. | Two more servers to run, and labels kept few so the series don't grow with the business. |

### Analytics

The admin page shows what has sold and the revenue, live. They come from a read model that counts what sales publishes, so it's analytics that never touches the store sales is saved in.

| Decision | Why | Cost |
|---|---|---|
| [Sales are a read model that can be rebuilt](docs/design/events.md#sales-a-read-model-that-can-be-rebuilt). `ProductSales` is folded from what sales publishes, and the admin page can throw it away and build it again. | It shows that a read model is disposable, and that a transaction can count each sale once. | It can lag the latest order. |

### Load testing

A shop is easy to reason about with one shopper. Simulated shoppers show what happens with hundreds.

| Decision | Why | Cost |
|---|---|---|
| [Simulated shoppers use the shop over HTTP](docs/operating/shoppers.md). They arrive at a rate rather than taking turns, and every run's requests are decided up front from a seed. | A slow shop gets the same requests later, so the queue shows, and two runs do the same work. | A few requests still depend on the answers, such as asking again after `CHECKOUT_IN_PROGRESS`. |
| [Settings are compared in rounds](docs/operating/shoppers.md#comparing-settings). `./bench.sh` starts a fresh cluster for each run, and the settings take turns. | A difference that every round agrees on can be believed. | Each run deletes the shop's data, and the shoppers and servers still share one machine ([#57](PLAN.md#57-a-load-test-still-shares-one-laptop)). |

## Architecture

### Modules and layers

Layering rules tend to erode when the only thing holding them up is convention. Sooner or later someone imports a repository into a route because it's the quickest fix. So the application is split into Gradle modules, and each layer can only use what its build file declares. If a layer reaches for something it shouldn't, the build fails.

| Module | What it is | Depends on |
|---|---|---|
| [`commerce-validation`](commerce-validation/module.md) | Validation functions and their errors | `kotlin-result` |
| [`commerce-core`](commerce-core/module.md) | The domain and the services, with no framework or infrastructure | `commerce-validation`, `kotlin-result`, coroutines |
| [`commerce-messaging`](commerce-messaging/module.md) | The broker-neutral messaging port, and the topics, subscriptions and dead letters that run on it | `commerce-core`, Jackson |
| [`commerce-avro`](commerce-avro/module.md) | Events and stored state as Avro, with each schema's history | `commerce-messaging`, Avro |
| [`commerce-fakepayments`](commerce-fakepayments/module.md) | How the fake payment processor answers each call | `commerce-core`, `commerce-avro` |
| [`commerce-kafka`](commerce-kafka/module.md) | The event logs on Kafka, and the aggregates, payment calls and sales report on Kafka Streams | `commerce-messaging`, `commerce-avro`, `commerce-fakepayments`, Kafka, Kafka Streams |
| [`commerce-search`](commerce-search/module.md) | The search index port | coroutines |
| [`commerce-opensearch`](commerce-opensearch/module.md) | The search index on OpenSearch | `commerce-search`, Jackson |
| [`commerce-s3`](commerce-s3/module.md) | The photo store on SeaweedFS, or any store that speaks S3 | `commerce-core` |
| [`commerce-http`](commerce-http/module.md) | The routes, signing in, the wire types and the React frontend's build | `commerce-core`, Ktor, Jackson |
| [`commerce-infrastructure`](commerce-infrastructure/module.md) | The periodic jobs and the product search | `commerce-messaging`, `commerce-search` |
| [`commerce-shoppers`](commerce-shoppers/module.md) | Simulated shoppers and an admin, for a demo or a stress test | `commerce-http`, for its wire types, Ktor's client |
| [`commerce-seed`](commerce-seed/module.md) | What the shop is seeded with, and the `Seeder` that saves it | `commerce-infrastructure`, Jackson |
| [`commerce-app`](commerce-app/module.md) | `Dependencies`, `EventLogger`, `main`, and the integrated suite | All of the above, Netty, logback, Jackson |

Each module's `module.md` says what's in it, and is its page in the [API docs](docs/operating/build-and-test.md#api-docs).

The most important module is `commerce-core`, because it holds the business logic, and it has no framework or infrastructure at all. It can't log, use Ktor, see how a repository is implemented or schedule work. It only uses coroutines because its functions suspend and its events are flows. The one place it reads the clock is `now()` in `service/Clock.kt`.

`commerce-http` never sees infrastructure either. Each route makes one service call and converts the result to wire types with `toApi`. When a response needs several aggregates, the service puts them together in a view, such as `CartView`, so lookups and money arithmetic stay out of the HTTP layer. The wire types are separate from the domain types, so the API is free to differ from the model.

`commerce-messaging` is where a broker plugs in. Logs carry events as objects, and how they get written down is up to each log, so the services and handlers never see a broker's format. A broker's log has to pass `EventLogContract`, as Kafka's does. What runs on the logs is here too, beside the port: `Topics`, the subscriptions and their dead letters, and `TopicServiceLog`. So everything that reads and writes the topics is in one place, and none of it sees a broker.

`commerce-infrastructure` holds the product search and the periodic jobs. It doesn't know about Kafka or OpenSearch either, only the ports, and its tests mock them. In fact only the module that implements a server tests on it: the repositories are tested on Kafka in `commerce-kafka`, and everything else against mocks of the ports it takes, as [Build and test](docs/operating/build-and-test.md#against-mocks) explains.

`commerce-seed` holds the data the shop starts with, and the `Seeder` that saves it. Its `seedShop` seeds the data it's given, which a node does once its server has started, through the repositories and with the same events as anything else: the 12 products in `Fixtures` for tests, and a running server adds the few hundred in `catalog.json`, read by `Catalog`, so that search has something to find. Seeding is a job of its own, so it's kept out of the wiring.

`commerce-app` puts it all together, and it's the only module that chooses Kafka, OpenSearch and the photo store. `Dependencies` is a plain class that builds the repositories and services. It takes the repositories as default arguments, so a test can swap one out. `main` builds a `Seeder` on the repositories it holds. Its integrated suite tests the parts together, on every server, as a node runs them, but only their green paths: a request that succeeds for every endpoint, starting again and a cluster, among others. Every edge case is tested in the layer it belongs to.

There are some rules the compiler can't check, such as no `var` in the domain and no `unwrap` in main code. `SourceRulesTest` checks those, as [Build and test](docs/operating/build-and-test.md#architecture-rules) explains.

### Packages follow the business

If you want to find the code for carts, you shouldn't have to look through one package of models, another of services and a third of repositories. Within `domain` and `service`, packages are grouped by [bounded context](docs/design/contexts.md) first, and then by part of the business. So everything about carts is in `domain.sales.cart` and `service.sales.cart`. What a context lets the others use is in its `published` package, such as `domain.catalog.published`. What every context shares stays at the layer's root, such as `Money` in `domain` and `ServiceLog` in `service`.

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

Every record the change leads to carries the request's correlation ID in a header, including what other contexts do because of it, and the response sends it back as `X-Correlation-ID`, so one request can be followed through every topic. Each record also says who acted, the shopper or admin whose request it was, and which subscription or job wrote it, if one did, and the admin's records page finds every record by either. See [Following a request](docs/design/processes.md#following-a-request), [Who acted](docs/design/processes.md#who-acted) and [Finding what a request did](docs/design/processes.md#finding-what-a-request-did).

### Commands, queries and background work

A command goes to an aggregate, which handles it and gives back an event or an error, and then the event is saved. A query reads from the repositories and puts together a view, such as a cart with its product details, or a product with how many are in stock. Domain events are saved to one topic per aggregate. That topic is where the aggregate is stored, and it's what the event log in the UI follows. Integration events are what one context tells the others. They're published from the saved change that causes them and delivered by subscriptions, which is how reporting stays up to date and how returns are [choreographed](docs/design/processes.md). Each aggregate also keeps its current state, so a read never replays its events, as [How aggregates are stored](docs/design/domain.md#how-aggregates-are-stored) explains.

The repositories and the sales report are in `commerce-kafka`, beside the [Kafka Streams](docs/infrastructure/kafka-streams.md) topologies they save and count through, rather than in each context's package, since they're how one broker keeps the aggregates.

Background work, such as expiring reservations, is an ordinary service method that does one run. That way a test can simply call it. `PeriodicJob` in infrastructure only provides the timer. If a run throws, it reports `PeriodicJobFailed` and tries again at the next interval. In fact every loop that lives as long as the server keeps going after a failure: the subscriptions, the logger's consumers, the periodic jobs and the Kafka ownership thread. If one of them stopped, its work would stop for good while the server carried on serving as if nothing was wrong.

## A purchase, end to end

Here's what happens as a shopper goes from opening the shop to paying, and what the admin does when something comes back.

| Step | Request | Handled by | Events |
|---|---|---|---|
| Open the shop | `GET /products`, `GET /cart`, `GET /cart/checkout` and `GET /events` | | |
| Fill the cart | `POST /cart` with the first item, which starts the shopper's session, then `POST`, `PATCH` or `DELETE` on `/cart/items` | `CartService.createCart` the first time, then `CartService` and `Cart` | `CartCreated` and `ShopperCreated` the first time, then `CartItemAdded`, `CartItemQuantityUpdated`, `CartItemRemoved` |
| Dismiss product changes | `POST /cart/items/{productId}/acknowledge` | `CartService`, `Cart` | `CartItemProductVersionChanged` |
| Start a checkout | `POST /cart/checkout` | `CheckoutService.start` | `StockReserved` per line, `CheckoutStarted`, `CartCheckoutStarted` |
| Pay | `POST /checkout/{id}/complete` | `CheckoutService.complete` | `CheckoutCompletionBegan`, `PaymentAuthorized`, `PaymentCaptured`, `CartCheckedOut`, `OrderPlaced`, `CheckoutCompleted`, then `StockCommitted` when inventory hears of `CheckoutPaid` |
| Cancel | `POST /checkout/{id}/cancel` | `CheckoutService.cancel` | `CheckoutEnded(CANCELLED)`, `StockReleased(REQUESTED)`, `CartCheckoutEnded` |
| Let it expire | none: a sweep runs every 5 seconds | `CheckoutService.expireReservations` | `StockReleased(EXPIRED)`, `CheckoutEnded(EXPIRED)`, then `CartCheckoutEnded` on the cart's next change |
| Sign in | `GET /auth/sign-in`, then Keycloak's form, then `GET /auth/callback` | `CartService.moveCart`, then `CartService` when the cart is next used | `CartOwnerChanged`, then `ShopperCreated`, `ShopperCartChanged` or `ShopperCartReceived`, and later `CartItemsMerged`, `CartMerged` and `ShopperCartMerged` if the account had a cart |
| Leave the cart | none: a sweep runs every hour, and reaps a cart left for 30 days | `CartService.expireCarts` | `CartExpired` |
| Return items (admin) | `POST /admin/orders/{id}/returns` | `ReturnService.startReturn`, then `InventoryService`, `RefundService` and `ReturnService` as each hears of the last | `ReturnStarted`, then `StockReturned`, `ReturnRestocked`, `PaymentRefunded`, and `ReturnRefunded` or `ReturnRefundFailed` |

After each action the shop reloads the cart, its checkout and the products, whether the action worked or not. Why the steps happen in this order is covered in [Checkout](docs/design/checkout.md).

## Further reading

The documents are meant to be read in phases. The design comes first, and needs no broker or server to make sense. Then come the servers that the ports are implemented on, and last, how to build, test, run and measure the shop. If you're new to the code, the domain model is a good place to start.

| The design | Covers |
|---|---|
| [Domain model](docs/design/domain.md) | Aggregates, commands and events, always-valid objects, validation, money, products and languages, photos, stock |
| [Bounded contexts](docs/design/contexts.md) | The contexts, the map between them, the shared kernel and the rule that checks it |
| [Processes across contexts](docs/design/processes.md) | Orchestration and choreography, topics as the store, subscriptions, what reacts to what, following a request, who acted, finding what a request did, and dead letters |
| [Checkout](docs/design/checkout.md) | The checkout and its reservation, starting and completing, payment, idempotency, expiry |
| [Returns](docs/design/returns.md) | Returning items, making every step safe to repeat, resuming, and refusals |
| [Concurrency](docs/design/concurrency.md) | Why most aggregates are optimistic and a product's stock takes turns |
| [Errors](docs/design/errors.md) | `Result` versus exceptions, and how errors pass through the layers |
| [Events, logging and projections](docs/design/events.md) | How every change reaches a topic, and how topics are logged, streamed over SSE and projected into revenue and sales |
| [Product search](docs/design/search.md) | The search as a read model, matching and ordering by name in each language, listing a family once, narrowing by attributes with a count for each value, and building it again |
| [HTTP API](docs/design/http-api.md) | Routes, status codes, `ApiError` and languages |
| [Identity and sessions](docs/design/identity.md) | Identity as a generic subdomain, anonymous and signed-in shoppers and admins, sessions in sealed cookies, signing in and out, and programs signing in |
| [Frontend](docs/design/frontend.md) | The shop and admin pages, state, errors, the event and entity logs, the records page, i18n and accessibility |

| Infrastructure | Covers |
|---|---|
| [Kafka](docs/infrastructure/kafka.md) | Partitions, what a topic keeps, consumer groups, reading without a group, Avro and its schema history, and staying broker-neutral, compared with Pulsar |
| [Kafka Streams](docs/infrastructure/kafka-streams.md) | How a save works, what each aggregate asks of its task, how any node saves anything, keys kept in one partition, and the sales report |
| [SeaweedFS](docs/infrastructure/seaweedfs.md) | The photo store on S3, signing its own requests, what it keeps, and its tests |
| [Keycloak](docs/infrastructure/keycloak.md) | Running it, the realm file, the shop's look on its sign-in pages, what the server asks of it, and its tests |
| [OpenSearch](docs/infrastructure/opensearch.md) | Why the search needs a server, matching without OpenSearch's analysis, versions and refreshing, grouped pages, counting facets, and knowing the index has been built |

| Operating | Covers |
|---|---|
| [Running as a cluster](docs/operating/cluster.md) | Seeding, with its placeholder and generated photos, starting up, background work across nodes, and running three servers behind a balancer |
| [Shoppers](docs/operating/shoppers.md) | Simulated shoppers and an admin for a demo or a stress test, the traffic they send, and reading their report |
| [Telemetry](docs/operating/telemetry.md) | Each server's metrics, Prometheus and the Grafana dashboard, which labels to use, and the test that keeps the dashboard honest |
| [Build and test](docs/operating/build-and-test.md) | How Gradle builds the frontend and the API docs, the tests, the architecture rules and coverage |

[The specs](specs/) hold what's being built, planned or proposed, and [the plan](PLAN.md) holds what's out of scope and the known gaps. `./scripts/ralph-loop.sh plan` writes specs' steps from the code, and `./scripts/ralph-loop.sh` builds the queued specs a step at a time, as [the constitution](.specify/memory/constitution.md) describes.
