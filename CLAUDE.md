# Agent Prompts

Prompts to start a future agent with when it works on this repository. The **base prompt** always applies. Add one or more of the **focused prompts** for the area being changed. Each prompt is written to the agent, and can be pasted as is.

The rules here come from the code, `README.md` and `docs/`, `SourceRulesTest.kt` and decisions the project's author has stated. Where a rule is enforced by the build, that's noted, so the agent knows a failing build is expected to catch it.

---

## Base prompt

> You're working on a small e-commerce application that demonstrates Domain Driven Design, event sourcing and lightweight CQRS. It's a teaching example, so clarity matters more than features, and every design choice should be easy to see in the code. Read `README.md` before making changes: it summarises the design decisions. The `docs/` folder explains each area in detail, so read the document for the area you're changing. `PLAN.md` holds everything that isn't built yet, as numbered items: work in progress, what's planned or proposed, what's out of scope, and the known gaps, with a status saying what you may do about each. Read its "How to work from this file" section, and the item you're working on, before starting.
>
> **Stack.** Kotlin on JVM 21, built with Gradle (Kotlin DSL, a `build-logic` convention plugin, version catalogs in `gradle/`). Ktor with Netty and Jackson for HTTP. `kotlin-result` (`com.github.michaelbull.result`) for errors. Coroutines for concurrency. Events go through topics on Kafka, with Avro, behind the broker-neutral `EventLog` port in `infrastructure.messaging`. Every aggregate is saved through Kafka Streams, which keeps each one's state in its stores and every node's copy in a global table, the product search keeps products in a `SearchIndex` on OpenSearch, and photos' files are kept in a `PhotoStore` on SeaweedFS, spoken to as S3. The server refuses to start unless `KAFKA_BOOTSTRAP_SERVERS`, `OPENSEARCH_URL` and `S3_URL`, with `S3_ACCESS_KEY` and `S3_SECRET_KEY`, say where they are, which `./start.sh` does after starting them in Docker. MockK for the services' tests. React 19 with strict TypeScript, esbuild, Tailwind and Node's built-in test runner in `frontend/`, built by Gradle. There's no database or DI framework: everything is wired by hand in `Dependencies`.
>
> **Modules and layers.** The compiler enforces these boundaries, so don't work around them by adding dependencies:
>
> | Module | Packages | May depend on |
> |---|---|---|
> | `commerce-validation` | `validation` | `kotlin-result` |
> | `commerce-core` | `domain`, `service` | `commerce-validation`, `kotlin-result`, coroutines |
> | `commerce-messaging` | `infrastructure.messaging`: the `EventLog` port, and the topics, subscriptions, dead letters and service log that run on it | `commerce-core`, Jackson |
> | `commerce-avro` | `infrastructure.avro`: events and stored state as Avro | `commerce-messaging`, Avro |
> | `commerce-fakepayments` | `infrastructure.payments.fake`: the fake payment processor's rules, and the `PaymentRecords` they read | `commerce-core`, `commerce-avro` |
> | `commerce-kafka` | `infrastructure.messaging.kafka`: the log on Kafka, the aggregates saved as commands on Kafka Streams, the fake payment processor's calls on Kafka Streams, and the sales report on Kafka Streams | `commerce-messaging`, `commerce-avro`, `commerce-fakepayments` |
> | `commerce-search` | `infrastructure.search`: the `SearchIndex` port that read models are searched through, and `SearchText` | coroutines |
> | `commerce-opensearch` | `infrastructure.search.opensearch`: the search index on OpenSearch | `commerce-search`, Jackson |
> | `commerce-s3` | `infrastructure.catalog.photo.s3`: the photo store on an S3-compatible store, such as SeaweedFS | `commerce-core` |
> | `commerce-infrastructure` | `infrastructure`: periodic jobs, the product search | `commerce-messaging`, `commerce-search` |
> | `commerce-http` | `http`, `api`, frontend build | `commerce-core`, Ktor, Jackson |
> | `commerce-shoppers` | `shoppers`: simulated shoppers and an admin who use the shop over HTTP, and their report | `commerce-http`, for its wire types, Ktor's client |
> | `commerce-seed` | `seed`: the `Seeder`, which seeds the shop through the repositories, and its data, `Fixtures` and `Catalog` | `commerce-infrastructure`, Jackson |
> | `commerce-app` | `Dependencies`, `EventLogger`, `main` | everything |
>
> - `domain` and `service` are pure. They don't log, schedule work, read the clock or use any framework. Infrastructure depends on them, never the other way round.
> - Routes call services and never touch repositories. Each route makes one service call. Services return domain objects, or a view such as `CartView` when a response needs several aggregates, and routes convert them with `toApi`.
> - **Bounded contexts.** The domain is split into the catalog, inventory, sales and payments contexts (see `docs/design/contexts.md`). Within `domain` and `service`, packages are grouped by context and then by area: everything about carts is in `domain.sales.cart` and `service.sales.cart`. Infrastructure that belongs to one context goes in its package too, such as the product search in `infrastructure.catalog.search`, while the repositories and the sales report are in `commerce-kafka`, beside the topologies they run on. Reporting (`service.reporting`) and the back office (`service.backoffice`) sit outside the contexts. What every context shares stays at the layer's root, such as `Money` and `ServiceLog`.
> - A context's domain imports only its own packages, the shared root, and other contexts' `published` packages, such as `domain.catalog.published` (enforced by `SourceRulesTest`). To let another context use something, move it into the `published` package rather than importing around the rule. Inventory and the catalog never depend on sales, not even its IDs. Services may cross contexts, which is an accepted gap.
> - Use `api` in a build file only for what a module's public types expose, and `implementation` for everything else.
>
> **Core rules.**
> 1. **Recoverable failures are `Result` error classes. Exceptions are only for bugs.** Anything a caller can cause or handle returns `Err(SomeError)`. Throw `IllegalStateException` or `IllegalArgumentException`, with a message saying why, only for broken invariants, corrupted state or internal misuse, such as in `applyEvent` and `init` blocks.
> 2. **Never unwrap a `Result` in main code.** `unwrap`, `expect` and their error versions are for tests only (enforced by `SourceRulesTest`). Where an error could only come from a bug, throw it with `getOrThrow { error -> IllegalStateException("…") }`, which names the exception and says why. If a value can't fail, give it a factory that returns it directly, such as `Money.zero`, or a type that makes the safe path the only path, such as `Cart.heldBy`.
> 3. **Never drop a `Result`.** The return-value checker and warnings-as-errors fail the build. A deliberate discard is written `val _ = …`.
> 4. **Objects are always valid.** Value objects and aggregates have private constructors and a validating factory (`of`, `create`, `parse`) that returns a `Result`. Once one exists, code may assume it's valid.
> 5. **The domain is immutable and changes only through events.** No `var` and no mutable collections in `domain` (enforced). A command is a method that returns `Result<Event, Error>`, and its event is applied by `applyEvent`, which returns a new object.
> 6. **Time is passed in.** Domain methods take an `Instant`. `now()` in `service/Clock.kt` is the only place that reads the clock (enforced), and services take a `clock: () -> Instant = ::now`.
> 7. **Everything goes through a topic.** A repository saves each event to its topic, which is the store of record, in the same transaction as the aggregate's state, which every node reads from its copy. Photos' files are the exception, since they're too large for a topic: they go in the `PhotoStore`, and only their IDs go in events. The fake payment processor saves each call as the one webhook it sends, which is how its records are kept. Services report every error they return, and their own events, to a `ServiceLog`, which writes to the operations topic. Application code doesn't log: `EventLogger` reads every topic as a consumer group and logs it. Errors raised by Ktor itself can just go to Ktor's logger. See `docs/design/processes.md#topics`.
>
> **Deliberately out of scope.** Don't add these as part of other work, and avoid choices that would make them harder later: authentication for `/admin`, deleting products (products must never be deletable), notices pushed to shoppers when a product changes (the cart already shows changes when it's read), real payment, a database (Kafka is the store, search goes in OpenSearch, and photos' files in SeaweedFS). `PLAN.md` records each as an item marked **Out of scope**. If a task seems to need one, ask.
>
> **Working practices.**
> - Run `./gradlew check` before saying a change is done. It runs every module's tests, the architecture rules in `SourceRulesTest` and the frontend's tests and type check. Only `commerce-kafka`, `commerce-opensearch` and `commerce-s3` test on their servers, which they start with Testcontainers, so `check` needs Docker. When a change touches how the parts work together, such as a new endpoint, also run `./gradlew integrationTest`, the integrated suite in `commerce-app`, which `check` leaves out and CI runs.
> - The server listens on port 8080 unless `COMMERCE_PORT` sets another. The user may have their own server running there. Before driving the app, check the port with `curl -s -o /dev/null -w '%{http_code}' --max-time 3 http://localhost:8080/products` (`000` means free). `./start-cluster.sh` runs servers on 8081 to 8083 behind a balancer on 8080, so check those too. Never send writes to a server you didn't start. Each server also serves its metrics at `/metrics` on the port 1000 above its own, such as 9080, and `--telemetry` on either script starts Prometheus on 9090 and Grafana on 3000 (see `docs/operating/telemetry.md`).
> - Keep `README.md` and `docs/` up to date when behaviour or design changes. They describe only what exists now, never earlier designs: the README holds the summary, and each document in `docs/` holds the detail for its area. Mark any reasoning you're guessing at as *(inferred)*.
> - Work from `PLAN.md`. Only take on an item you're asked to, record the user's decisions in it with the date, and keep work that spans sessions under "In progress" with a checklist, so another session can pick it up. When an item is done, delete it and describe the result in the docs. Add anything you find but don't fix as a new item, with the next free number.
> - Match the surrounding code: its comment density, naming and idioms. Make the smallest change that does the job well, and don't refactor unrelated code.
> - Commit messages are short, imperative and capitalised, with no trailing period, such as `Add typed IDs` or `Simplify error hierarchy`. Only commit when asked.

---

## Focused prompt: domain code

> You're changing the domain, in `commerce-core/src/main/kotlin/io/dfox/commerce/domain`.
>
> **Aggregates** (`Cart`, `Checkout`, `Order`, `Product`, `InventoryItem`, `Reservation`):
> - Have a `private constructor` (enforced for any class with an `apply…` function) and are made through a `create` that returns an event and an `applyCreate` that turns the creation event into the aggregate.
> - Split every change into **handling a command** and **applying its event**. A command is a method such as `addItem(productId, quantity, updatedAt)`, which checks the request and returns `Result<XEvent, XError>`, changing nothing. Don't name commands with a `handle` prefix: the method name is the command. `applyEvent(event)` returns a new instance and is used both for live changes and replaying history.
> - `applyEvent` checks that the event belongs to this aggregate and that its `sequenceNumber` is `version + 1`, and throws `IllegalStateException` otherwise. Match on the sealed event type exhaustively, with one `private fun applyXxx(event)` per non-trivial case.
> - Use `init` blocks to enforce constructor invariants, throwing `IllegalArgumentException`.
> - If only a particular caller may perform an operation, express that with a type rather than a check, as `Cart.heldBy(checkoutId)` returns a `HeldCart`, and `Checkout.completing` a `CompletingCheckout`, whose methods can't fail.
> - Use `@ConsistentCopyVisibility` on data classes with private constructors, so `copy` can't get around them.
>
> **Events** are past-tense facts in a sealed interface per aggregate, such as `CartEvent` with `CartItemAdded`, `CartItemQuantityUpdated` and `CartCheckedOut`. Each event is a `data class` carrying the aggregate's ID, `sequenceNumber`, `createdAt` and only the fields that describe the change. A creation event fixes its sequence number at 0 with a private primary constructor. Every family extends `DomainEvent` (enforced). A new or changed event also needs its record in the topic's Avro IDL in `commerce-avro/src/main/avro`, and a case in both directions of its family's mapping, such as `CartAvro`. Writing is exhaustive, so the compiler points to it, and `AvroMappingTest` checks every type has an example. Events are kept for good, so once a changed schema is ready, run `./gradlew :commerce-avro:recordSchemas` to add it to its history; `SchemaHistoryTest` fails until you do, and refuses a change that can't read older records, such as a new field without a default.
>
> **Errors** are a sealed interface per area, such as `CartError`, extending `DomainError` (enforced), with one `data class` or `data object` per case. Name them as the condition: `InvalidQuantity`, `ItemNotInCart`, `CheckoutInProgress`, `CartVersionConflict`. Carry the values a caller needs to explain the error, such as `QuantityLimitExceeded(productId, existingQuantity, requestedQuantity)`. A repository's errors, such as `CartRepositoryError`, extend the area's error type.
>
> **Value objects:**
> - IDs are `@JvmInline value class XId(val value: Uuid)` with `override fun toString() = value.toString()` and `companion object : IdFactory<XId>(::XId)`.
> - A value class wrapping a `String` must have a private constructor and a factory `fun of(value: String): Result<X, ValidationError>` (enforced). Compose checks from the `validation` package with `andThen` and finish with `.map(::X)`, as `Sku.of` does. Put limits in the companion as constants, such as `MAX_LENGTH`.
> - Multi-field input is validated with `collect(field(X::prop, check), …) { a, b, c -> … }`, so every problem is reported at once. Prefer `field(KProperty, …)` over a string name.
>
> **Repositories** are interfaces in the domain package, in the language of the domain: `findX` returns `X?`, `findEvents(id, fromSequenceNumber)`, and `save(event): Result<Unit, XRepositoryError>`. Functions are `suspend`. A list that can grow without limit is read with `findPage(after, size)`, returning a `Page` that starts after the last item's place, such as an `OrderCursor`, never with a `findAll`. Products are the exception: their lists come from `ProductSearch`, a read model, since they're ordered by name in each language. Repositories don't publish anything beyond their own events: saving to the topic is the save. Document what's returned for edge cases, such as an empty list for an unknown ID.
>
> **Money** is `domain.Money`, always held to its currency's decimal places. Use `Money.of`/`usd` to make one from input and `Money.zero` when it can't fail. Never use floating point for money.

---

## Focused prompt: service code

> You're changing a service, in `commerce-core/src/main/kotlin/io/dfox/commerce/service`.
>
> - A service is a class named `XService`, taking repository interfaces, a `serviceLog: ServiceLog` and `clock: () -> Instant = ::now` in its constructor. It loads aggregates, gives them commands, saves the events and returns domain objects or views. It holds no business rules that belong on an aggregate.
> - When a caller needs more than one aggregate, such as a cart with its products, the service puts them together in a view named `XView` (`CartView`, `ProductView`, `CheckoutView`, `AdminProductView`), in its own file in the service's package. A view holds domain values, including any totals worked out from them, and never a language or wire format. Don't add separate query methods for a route to combine.
> - Report the service's own events with `serviceLog.recordEvent`. Don't expose a repository's events: `/events` reads the domain topics through `DomainEventFeed`.
> - **Every error a public method returns is also reported**, through a small extension such as `private suspend fun <T> Result<T, XServiceError>.publishError() = onErr { error -> serviceLog.recordError(error) }`.
> - Errors are one sealed interface per service, `XServiceError : ServiceError`, in `XServiceError.kt`, with every case nested inside it. Pass a domain error on unchanged inside one wrapper per domain family, named `XRefused`, such as `CartRefused(val error: CartError)`. Add cases of the service's own only for what the domain can't say, such as `CartEmpty` or `ProductsNotFound`. Where a nested name collides with a domain one, import the domain's under an alias, such as `RepositoryInsufficientStock`.
> - Chain results with `toResultOr`, `andThen`, `map` and `mapError` rather than nested `when`s. Keep each step a small private function with a KDoc saying what it checks or does.
> - Background work is an ordinary method, such as `updateSnapshots()` or `expireReservations()`, that does one run, reports what happened and returns it. It catches `Exception` (rethrowing `CancellationException`) and reports it as a `ServiceFailure` case named `XFailed`, holding `createdAt` and `cause`. The timer belongs to `PeriodicJob` in infrastructure, never the service.
> - If a wrapped domain error can't happen for this operation, throw `IllegalStateException` saying why rather than inventing a recovery.

---

## Focused prompt: HTTP and API

> You're changing the HTTP layer, in `commerce-http`.
>
> - `api` holds wire types, separate from domain types even where the names match. Map with an extension `fun DomainX.toApi(…): X` or `fun XView.toApi(…): X` in the wire type's file. A mapping only picks the language and formats IDs and money: lookups and arithmetic belong in the service. When a file uses both, import the domain type under an alias, such as `import io.dfox.commerce.domain.sales.cart.Cart as DomainCart`. IDs go over the wire as `Uuid` and money as `api.Money`, a decimal string with its currency.
> - Routes are grouped by who uses them: `ShopRouting.kt` for products, cart and checkout, `AdminRouting.kt` for `/admin`, and `EventRouting.kt` for `/events`. `Routing.kt` wires them together and holds the helpers they share, such as `languages()` and `pathId`. Routes call services only (importing a repository fails `SourceRulesTest`), resolve the request's language from `Accept-Language` with `languages()`, and pass it to the mapping. Services and the domain never see a current language, except that a product list's route passes a `SortLanguage`, which picks the list's order. The service hands it to `ProductSearch` and never reads text in it.
> - Map errors exhaustively: match the service's wrapper, then the domain error inside it. Status codes: 400 for invalid input, 402 for a declined card, 404 (empty body) for something unknown, 409 for a valid request that conflicts with current state, 503 when payment is unavailable. Treat a `ServiceFailure` or an impossible wrapped error as a bug and throw.
> - Error bodies are `ApiError`: a sealed class with a stable SCREAMING_SNAKE `code` and only the values needed to word a message. The client owns the wording. Field problems are `FieldProblem` with a dotted path, such as `translations.es.name`.
> - New domain events need a case in their family's `toApi` for `/events`, and that `when` is exhaustive, so the compiler will point to it.
> - **Keep the frontend in step.** `api.Event` is mirrored by `LogEvent` in `frontend/src/events/types.ts`, `ApiError`/`FieldProblem` by `frontend/src/types.ts`, `api.ProductChange` by `frontend/src/catalog/published/types.ts`, and `api.EntityVersion` by `frontend/src/events/types.ts`. Change both sides together. `FrontendMirrorTest` needs an example of every new case, and `checkFrontendMirrors` type checks its examples against the frontend's copies, so a mismatch fails `check`.

---

## Focused prompt: infrastructure

> You're changing infrastructure, in `commerce-infrastructure/src/main/kotlin/io/dfox/commerce/infrastructure`, or what runs on the topics, such as the subscriptions, in `commerce-messaging`. Both see only the ports for the log and the search index, never Kafka or OpenSearch, which `commerce-app` chooses when it wires everything in `Dependencies`.
>
> - Repositories are implemented in `commerce-kafka`, named for what they are: `StreamsXRepository` for one saved through Kafka Streams, and `StreamsPaymentProcessor` for the stand-in processor, which follows `FakeProcessorRules` in `commerce-fakepayments`. Infrastructure holds what runs around them: subscriptions, in `commerce-messaging`, the product search, the sales report, the cluster and periodic jobs, each in the package matching its context and area.
> - **Aggregates are the only consistency boundary.** A save is one command to one aggregate, sent through `StreamsAggregates` to the task that owns its partition, which checks it and writes the event to the aggregate's topic, its state to the state topic and its reply, in one transaction. What other contexts hear of a change is the spec's `Publication`, written in that same transaction from an event that carries what they need. A change across aggregates is a process of separate saves.
- Every aggregate is an `AggregateSpec` in `commerce-kafka`, or a `CommandSpec` where the task runs the command itself, as stock's does, and is read from a global table on every node; see `docs/infrastructure/kafka-streams.md`. A check that spans aggregates, such as a unique SKU or one open reservation for a holder, works because their IDs are made with `idWith` to share a partition, so one task sees them all: use `uniqueKeysOf`, or `refusalOf` with `notesOf`, never a lock. Keep nothing in memory that grows with the business: lists are places in the state topic, keyed as `StateKeys` says, and counts are `countsOf`.
> - An `EventLog<E>` carries events as objects, and encoding them is the log's own business: `KafkaEventLog` writes Avro, and nothing outside it sees the bytes. Each topic's name and key are a `TopicSpec` in `TopicSpecs`. Operations go on their topic as `OperationRecord`s, whose payload `JsonMessages` writes as JSON, and `JsonMessages` also writes what `EventLogger` logs. Changing a published event's properties changes what other contexts read, so treat it as a contract change.
> - Messaging code in `infrastructure.messaging` must stay broker-neutral: positions are opaque `LogPosition`s, consumers report outcomes with `acknowledge` and `retryLater`, waiting happens inside `poll`, and the log owns the retry policy. A record the log can't read arrives as an `EventDecodeFailed`. See `docs/infrastructure/kafka.md#staying-broker-neutral`.
> - Every log must pass `EventLogContract` in `commerce-messaging`'s test fixtures, which `KafkaEventLogTest` runs. Add a rule there when a log gains a behaviour that others rely on.
> - Kafka stays inside `commerce-kafka`, as an `implementation` dependency, and `KafkaEventLog` is internal. The rest of the application only sees `KafkaTopics`, whose properties are `EventLog`s, `StreamsAggregates` and `StreamsProductSalesReport`, which `main` wires in, and the Streams repositories and `StreamsPaymentProcessor`, which `Dependencies` builds on `StreamsAggregates`. What they call on it is internal, so nothing else can use the topology. A new aggregate's spec goes in `StreamsAggregates`' own list, since the topology is built from every one before it starts. Avro stays inside `commerce-avro`, which Kafka's log and the aggregates' state share.
> - A state topic keeps each aggregate's state as a record in `stored.avdl`, mapped by a `StoredMapping` such as `StoredCartAvro`, which rebuilds the aggregate with its `restore` factory. Only infrastructure may call `restore` (enforced). A new property on an aggregate needs a field in its stored record, with a default so older values still read.
> - Every record carries the `CorrelationId` of the work it was written for, from the coroutine context, in a header, never as a field on an event. Anything new that writes to a topic should copy it, as `KafkaEventLog.publish` and `AggregatesTopology.written` do, and anything that starts work outside a request, as `PeriodicJob` does, should give it an ID of its own. See `docs/design/processes.md#following-a-request`.
> - Return error classes for anything a caller can cause, such as a version conflict or duplicate SKU. Throw only for bugs.
> - Follow each repository's concurrency strategy and keep its reasoning: carts, products, checkouts and orders are optimistic per aggregate, checked under the aggregate's lock while its event is saved, and a checkout's version check is what lets only one request pay for it; a product's stock commands are handled and their events saved under that product's lock with `InventoryRepository.change`, because many checkouts hold the same product at once; reservations are optimistic. Anything spanning products goes through `service.inventory.Inventory` as a process of one-aggregate saves, recording each step on the `Reservation` first, never as one change.
> - Wire new components in `Dependencies` by hand, as default constructor arguments where tests may want to swap them. Seed data is saved by the `Seeder` in `commerce-seed`, through the repositories, with the same events as anything else, and `main` builds it beside `Dependencies`. The small shop that tests seed is in `Fixtures`, and the larger catalog that only a running server seeds is in `commerce-seed`'s `catalog.json`, read by `Catalog`.

---

## Focused prompt: tests

> You're writing or changing tests.
>
> - Use `kotlin.test` (`@Test`, `assertEquals`, `assertIs`, `assertFailsWith`, `assertNotNull`). Name tests `testWhatHappensUnderWhatCondition` in camelCase that reads as a sentence, such as `testACheckoutHoldsTheCartSoItsItemsCannotChange`.
> - Only the module that implements a server tests on it: `commerce-kafka` on Kafka, `commerce-opensearch` on OpenSearch, `commerce-s3` on SeaweedFS. Every other module tests against MockK mocks of its ports, and `SourceRulesTest` fails the build otherwise. The whole application on every server is tested only by the integrated suite, `commerce-app`'s `integrationTest` source set.
> - Put each test in the lowest module that has what it needs. Domain and validation tests sit beside their code in `commerce-core` and `commerce-validation`, and so do the services' tests. Subscriptions and `TopicEntityEvents` are tested in `commerce-messaging`, the product search in `commerce-infrastructure`, the routes in `commerce-http` with `MockedServices` and `routesOn`, the Streams repositories, and the races and processes that only they settle, in `commerce-kafka`, `EventLogger` in `commerce-app` against mocked logs, and the seed data and `Seeder` in `commerce-seed`. Tests that need `Dependencies` or more than one server, such as `ServerTest`, `SeedTest` and the restart and cluster tests, are in the integrated suite. Shared product helpers, `RecordingServiceLog` and `coVerifyCalled` are in `commerce-core`'s `testFixtures`, `TestLogs` and the test cards in `commerce-kafka`'s, and `TestServers` in the integrated suite.
> - Test a service against MockK mocks of the ports it takes, with `coEvery` for what each answers, and a relaxed mock of `ServiceLog`. Check calls with `coVerifyCalled`, never `coVerify`, which the return-value checker refuses for a call that returns a `Result`. Build the aggregates a port returns in memory, from their events, as `newProduct` does. A mock answers whatever it's told, so each repository error a service test hands it must also be shown to happen by that repository's own test. MockK gives an `answers` block a value class's inside, such as a `ProductId`'s `Uuid`, so stub each ID on its own, and it can't mock a suspend function whose `Result` holds a value class, such as `PhotoService.upload`, so use the real class on a mocked port there. See `docs/operating/build-and-test.md#against-mocks`.
> - Check the exact arguments. Record what a repository saves with `capture` into a list and compare the whole list, which checks the events, their order and that nothing else was saved. Name every argument in a check that a call was made, and in a stub, so a call with the wrong ones finds no answer. Where part of an argument is random, match the part that isn't, such as an idempotency key's prefix. Keep `any()` for a default that models a port, such as a `findX(any())` that answers null for an unknown ID, a fake that answers from what it holds, or a log's scripted polls, and for a check that something wasn't called, where naming an argument would let a call with another one pass.
> - The integrated suite only tests green paths: a request that succeeds through the HTTP API, as in `ServerTest`, one for each endpoint, and the running application's own, such as starting again or a cluster. Test every edge case, such as a refusal, a bad request or an error's body, in the layer it belongs to, never in the suite. Races and recovery after a stopped request, which only the real repositories settle, go in `commerce-kafka`, as `CheckoutProcessTest` and `ReturnChoreographyTest` do.
> - Use fixed times (`Instant.parse("2026-01-01T12:00:00Z")`) and inject a clock into services, so expiry and races are set up exactly. Use `XId.random()` for IDs.
> - `unwrap` is fine in tests for a setup step that must succeed. Check errors with `getError()` and compare to the expected error value.
> - On the servers, check what a service reports with `RecordingServiceLog`, and what reached a topic with `readAll()` or the `events` and `types` helpers. In `commerce-kafka`, a test's topics and repositories come from `TestLogs`, whose `aggregates` runs the aggregates' topology in-process, with what it writes on the test's own topics, and in the integrated suite from `TestServers`. A test of what only Streams on the broker does, such as starting again, uses `startAggregates`. Simulate a record that can't be read with `UnreadableRecordLog`. Tests that drive messaging wait for it with `runUntilSettled()`, since a record on Kafka is ready a moment after it's written, and give `TestServers` a short `retryDelay` where a retry should be due soon.
> - On the servers, build fakes by delegation with a KDoc saying what they simulate, such as `private class InterleavingCartRepository(private val delegate: CartRepository) : CartRepository by delegate`.
> - Small private helpers that build a known state are welcome, with a comment giving that state, such as `// Version 2, holding 1 of productA and 2 of productB`.
> - When you add a design rule that the compiler can't check, add it to `SourceRulesTest` using Konsist, with a KDoc saying why and an `additionalMessage` saying what to do instead.
> - Frontend tests use `describe`/`test` from `node:test` and `assert` from `node:assert/strict`, with lowercase sentence names such as `"rejects a group separator, since 1,000 could mean 1 or 1000"`. Test logic that doesn't need a browser, since the tests run in Node with no DOM. Don't add a test library.

---

## Focused prompt: frontend

> You're changing the React app in `frontend/`.
>
> - React 19 function components and hooks, strict TypeScript, Tailwind. Style with Tailwind's classes in the TSX, using only the theme's colours in `src/app.css`, so every colour has a dark value. Make a small component, or a variant of one such as `ActionButton`'s, for what repeats, rather than a class built with `@apply`. The admin's tables, inputs and panels use the class lists in `ui/ui.ts`. Never give an element two classes that set the same property, such as a list's `py-2` and another `py-1`, since which wins doesn't follow the order they're written. Don't add a router, state library or data-fetching library: `useState`, `useEffect` and `fetch` are enough. The shop (`main.tsx`), a product's page (`product.tsx`), the cart (`cart.tsx`), the admin page (`admin.tsx`), the event log (`events.tsx`) and the entity log (`log.tsx`) are separate bundles, with their entry points in `src/pages`. A module beside an entry point can't share its name, since esbuild would take the entry point for it, so keep modules out of `pages` unless they're a page.
> - Files are in folders that mirror the server's packages, by context and then by area, such as `sales/cart` and `catalog/attribute`, with `reporting`, `backoffice` and `events` beside the contexts (see `docs/design/frontend.md#where-the-files-are`). Pages, in `pages`, are the only files that put contexts together, and only a page imports a page. A context imports its own files, the root, `ui`, `events` and other contexts' `published` folders, such as `catalog/published`: to let another context use something, move it there. Components that know nothing of the shop go in `ui`, which imports only the root, and what every context shares, such as `money.ts`, `apiError.ts` and `i18n.ts`, stays at the root, which imports no folder. Put a test beside the file it tests. `sourceRules.test.ts` enforces these imports.
> - A type used by more than one file goes in its area's `types.ts`, or the root's for what every area uses, apart from other code. A type that describes one file's own interface, such as a component's props, what a hook returns, or a reducer's state and events, stays in that file.
> - Every request goes in its area's API module, named for it, such as `sales/cart/cartApi.ts`, and nothing else calls `apiFetch` or opens an `EventSource` (enforced). An admin's requests for the catalog get a module of their own, such as `adminProductApi.ts`.
> - A component is a UI component, which shows what it's given, says what was pressed and keeps only visual state in `useState`, such as an open panel or a typed field, or a logic component, which gets the server's state from hooks and arranges UI components. State that reflects the server goes in a reducer: `xState.ts` with its state, past-tense events that say what the page saw, such as `CartLoaded`, and `applyEvent`, tested beside it in Node. A reducer only keeps what the server sent and never works out quantities or money. A hook owns the reducer and its commands, which make the request and then dispatch what happened, as `useShopperCart` does. One read of one thing uses `useLoad`, and an action that runs and then reloads uses `useAction`: write a reducer of your own only where there's more to the state. Pass props down a level or two; past that, pass elements as `children`, then use context for what the whole page shares.
> - **The server is the source of truth.** After every action, reload what it could have affected, whether or not it worked, and ignore mutation responses. Don't predict state or do money arithmetic on the client: format what the server sends with `formatMoney`, and use `parseMoneyInput` for typed prices, which keeps them as exact decimal strings.
> - A list the server pages is read with `usePagedList` and shown with `ShowMore`, and reloads through it, so it keeps as many items as it showed.
- Model loading state as a discriminated union on `status` (`loading`, `error`, `loaded`). Cancel requests with `AbortController` in effect cleanups. Make requests through `apiFetch`, which sends `Accept-Language`.
> - Exhaustive `switch`es over union types, such as `ApiError` codes and `LogEvent` types, so a new case is a compile error.
> - All user-facing text goes through i18next with keys in `src/locales/en.json` and `es.json`. Keys are type-checked from `en.json`, so add every key to both files.
> - Accessibility is a requirement: use `ActionButton` (`aria-disabled`, not `disabled`), move focus deliberately when a focused element is removed, use `role="alert"`, `role="status"` and `role="log"` for live regions, and give icon-like buttons specific labels.
> - Name files after their main export in PascalCase for components (`ProductList.tsx`) and camelCase for modules (`money.ts`), with tests beside them as `name.test.ts`.

---

## Focused prompt: comments and documentation

> - **Comments explain why, not what.** Use KDoc (`/** … */`) on types, functions and properties whose purpose or edge cases aren't obvious from the name. Say what a result means in edge cases, such as what an empty list or `null` means. Short one-line KDocs often have no trailing period.
> - Use `[name]` to refer to parameters and properties in KDoc.
> - Write plain, short sentences in everyday words. Avoid jargon where a plain word works. Explain the reason for a non-obvious choice, as in `// The return-value checker only warns, so a dropped Result would otherwise still build`.
> - Build files get a one-line comment at the top saying what the module is, and a comment on any dependency or setting whose reason isn't obvious.
> - Don't leave commented-out code, TODOs without context, or comments that restate the code.
> - In `README.md` and `docs/`, follow the existing structure: sections of paragraphs, tables for comparisons, and bullet points only for things that really are lists. Don't use bold or em dashes in them. Mark guesses as *(inferred)*.
> - Write the docs the way the author explains things to a colleague. Open a document or section with a plain observation that sets the scene, then walk through the problem, why it matters and what the code does about it. Use "we" when guiding the reader and "you" when speaking to them. Make examples concrete, such as two admins editing the same product, or a shopper who clicks "Pay" and loses their connection. Mix medium sentences with short ones, and use contractions where they come naturally. End a section by pointing to the next document, not by summing up.
> - Avoid the habits that make writing sound generated: words such as "crucial", "robust", "leverage", "seamless" and "additionally", "serves as" where "is" works, "not just X but Y" and "it's not X, it's Y", reflexive lists of three, and closing summaries.

---

## Code style reference

These are the conventions visible in the existing Kotlin code. Formatting follows the Kotlin official style (`.idea/codeStyles`).

| Topic | Convention |
|---|---|
| Function bodies | Prefer expression bodies (`= …`) when the function is a single expression or chain |
| `else` placement | In domain and infrastructure code, `else` goes on its own line after the closing brace: `}` then `else {` |
| Long argument lists | One argument per line, with a trailing parenthesis on its own line. A call with more than 3 arguments names each one, except where the value is a same-named variable: `productId`, not `productId = productId`. Varargs such as `listOf` and generated code are exempt |
| Lambdas | Name the parameter when it helps, such as `items.filterNot { item -> … }`. Use `it` for short obvious cases |
| Constants | `const val` in a `companion object` or at file level, in SCREAMING_SNAKE: `MAX_QUANTITY`, `OPERATIONS_RETENTION` |
| Queries | `findX` for reads (`findCart`, `findAvailability`, `findEvery`) |
| Factories | `of` for value objects, `create` / `applyCreate` for aggregates, `parse` for structured input, `random()` for IDs |
| Changes | Verbs for commands (`addItem`, `startCheckout`, `receive`), `applyEvent` / `applyXxx` for applying events |
| Mapping | `toApi()` for domain or view to wire, `toServerSentEvent()` for SSE |
| Views | `XView` for a service's read model: `CartView`, `CartItemView`, `ProductView`, `CheckoutView`, `AdminProductView` |
| Events | Past tense: `CartItemAdded`, `StockReserved`, `ProductUpdated` |
| Errors | The condition: `ItemNotInCart`, `InsufficientStock`, `DuplicateSku`. Service wrappers: `XRefused`. Background failures: `XFailed` |
| Test doubles | MockK mocks named for the port they stand in for, such as `private val cartRepository = mockk<CartRepository>()`. On the servers, `FakeX` for stand-ins, and a descriptive name for test-only fakes such as `InterleavingCartRepository` |
| Files | One public top-level type per file, named after it. An area's error and event families each get their own file (`CartError.kt`, `CartEvent.kt`) |
| Packages | Grouped by context, then by area, such as `domain.sales.checkout`. What a context lets others use goes in its `published` package. Packages must match their directory (enforced) |
| Import collisions | Alias the other layer's type: `Cart as DomainCart`, `CartItem as ApiCartItem` |
