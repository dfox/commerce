# Commerce Example

A small e-commerce application that demonstrates Domain Driven Design, event sourcing and lightweight CQRS. A shopper fills a cart, checks out with stock held for 10 minutes, and pays with a fake card processor. An admin page edits products and stock, returns items from orders, and shows revenue live.

It's a teaching example, so clarity matters more than features. There's no database or DI framework: every component has a simple in-memory implementation, wired by hand, which shows where a production version would plug in. The topics are in memory too, unless Kafka is configured, which shows one such version plugged in. The stack is Kotlin on JVM 21 with Ktor, `kotlin-result` and coroutines, and a React 19 frontend built by Gradle.

This page gives the design in brief. The [`docs/`](docs) folder explains each part in detail.

## Quick start

| Task | Description |
|---|---|
| `./gradlew run` | Run the server. The shop is at http://localhost:8080/ and the admin page at http://localhost:8080/admin |
| `./start.sh` | Run the server with its topics on Kafka. It starts the broker and Redis with `docker compose up -d`, waits for them, and runs `KAFKA_BOOTSTRAP_SERVERS=localhost:9092 REDIS_URL=redis://localhost:6379 ./gradlew run`. Everything is saved in the topics, Redis keeps the repositories' copy of them, and both are kept between starts. `./reset.sh` starts afresh, and `docker compose down -v` deletes both servers' data. Every topic needs 12 partitions, so topics made before they did must be cleared with `./reset.sh` first. Topics written before `CheckoutCompleted` and `ReturnRestocked` carried what their integration events need can't be read either, so clear those too. `COMMERCE_PORT` sets the port, 8080 unless it's set, and `COMMERCE_ADDRESS` where other nodes reach this one. See [Running as a cluster](docs/cluster.md) |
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
| **[Nothing logs, everything goes through a broker](docs/events.md).** Repositories save their events to topics, which are becoming the store of record, and services report their events and errors to an operations topic. The topics work as Kafka or Pulsar topics would. | The logs, the event log in the UI, the other contexts and the read models all read topics, so nothing is lost when a reader falls behind, and a broker could replace the in-memory one. | More moving parts, and the logs and the UI see a change a moment after it happens. |
| **[A product's history comes from its events](docs/domain.md#products-prices-and-languages).** The admin page shows every version of a product and what changed in each, rebuilt with the same code as a live change. | Auditing comes for free, since nothing extra is stored. | Each view of the history replays the product's events. |
| **[Returns are choreographed](docs/processes.md).** Each context reacts to the others' integration events, which are published from the saved change that causes them, and subscriptions deliver at least once. The log works as a Kafka or Pulsar topic would, so a broker could replace it. Checkout stays orchestrated, so both patterns can be compared. | Nothing coordinates a return, every step is safe to repeat, and a return finishes after a failure or a lost signal. | The flow is spread across contexts, and the admin sees a return finish a moment after asking for it. |
| **[Sales are a read model that can be rebuilt](docs/events.md#sales-a-read-model-that-can-be-rebuilt).** `ProductSales` is folded from what sales publishes, and the admin page can throw it away and build it again. | It shows that a read model is disposable, and that applying an event twice must be harmless. | It can lag the latest order. |
| **[A cart shows what changed since each item was added](docs/domain.md#what-changed-since-it-was-added).** A cart item records its product's version, and the cart compares that version, loaded from its events, with the current one. The shopper can dismiss the changes, which records the version they were shown. | Changes are worked out from history rather than stored, so nothing has to react when a product is edited. | Every cart read rebuilds one past version per item. |
| **[Adding to a cart holds nothing](docs/checkout.md#adding-to-a-cart-holds-nothing).** Stock is only reserved when a checkout starts. | Abandoned carts can't lock up inventory. | A shopper can find out at checkout that an item has sold out. |
| **[A checkout holds the cart and fixes its prices](docs/checkout.md#the-checkout-holds-the-cart).** A `Checkout` aggregate in sales owns the prices and decides what can happen, and inventory only holds stock for it. | Cart, checkout and inventory share no transaction, so the hold keeps them from disagreeing. Nothing after payment can fail for a business reason, so no payment needs undoing. | Starting writes to inventory and the checkout separately, so a crash between them strands stock until it expires. |
| **[Bounded contexts, with the boundaries checked](docs/contexts.md).** Catalog, inventory, sales and payments are each a package, and use only what the others put in their `published` packages, which `SourceRulesTest` checks. | Inventory and the catalog know nothing of sales, so sales can change without them. | Services still cross contexts directly, and the shared kernel ties orders to the catalog's types. |
| **[Expiry is logical first and physical later](docs/checkout.md#expiry-is-logical-first-and-physical-later).** Reads treat a checkout and its stock as expired from `expiresAt`, and a sweep catches the records up. | Correctness never depends on a timer firing on time. | Expiry is checked in several places. |
| **[Optimistic locking for carts and products, one lock for inventory](docs/concurrency.md).** | Cart conflicts are rare, while a reservation spans many products and must never oversell. | Every stock change waits its turn. |
| **[Long lists come in pages](docs/http-api.md#long-lists-come-in-pages).** Products and orders are read a page at a time, each page starting after the last item's place rather than after a count of items. | A list can grow without the server or the browser holding all of it, and an item added meanwhile isn't shown twice or skipped. | Products are in SKU order rather than by name, and a reload reads again every page that was showing. |
| **[The server is the source of truth](docs/frontend.md#the-server-is-the-source-of-truth).** The client reloads after every action and does no money arithmetic. | One simple path for state, with no predictions to get wrong. | Extra requests. |

### Left out on purpose

| Absent | How the application behaves instead |
|---|---|
| Real payment | `FakePaymentProcessor` decides each payment from a test card's token. No money moves. |
| A database | Kafka is the store: every aggregate is saved as its events in its topic. Redis keeps the repositories' copy of the topics, with how far through each it has got, so a restart carries on from there. Run in memory, a restart resets everything. |
| Users and authentication | There is one seeded cart, and its ID is hard-coded in `App.tsx`. Anyone who can reach the server can use `/admin`. |
| Discounts, tax, shipping and other currencies | A checkout's total is its unit prices times its quantities, in USD. |
| Deleting products | Carts and reservations refer to products, so products stay. Removing all of a product's stock stops new sales. |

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
| Catalog | `catalog.product` | `Product` | | `InMemoryProductRepository` |
| | `catalog.published` | `ProductId`, `Sku`, `ProductTranslations` | | |
| Inventory | `inventory` | `InventoryItem`, `Reservation` | `InventoryService`, and `Inventory`, which runs steps across products | `EventSourcedInventoryRepository`, `EventSourcedReservationRepository`, `EventSourcedRestockRepository` |
| | `inventory.published` | `ReservationId`, `RestockId`, `InventoryIntegrationEvent` | | |
| Sales | `sales.cart` | `Cart` | `CartService` | `InMemoryCartRepository` |
| | `sales.checkout` | `Checkout` | `CheckoutService` | `InMemoryCheckoutRepository` |
| | `sales.order` | `Order` | `ReturnService` | `InMemoryOrderRepository` |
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
| [Errors](docs/errors.md) | `Result` versus exceptions, and how errors pass through the layers |
| [Events, logging and projections](docs/events.md) | How every change reaches a topic, and how topics are logged, streamed over SSE and projected into revenue and sales |
| [HTTP API](docs/http-api.md) | Routes, status codes, `ApiError` and languages |
| [Frontend](docs/frontend.md) | The shop and admin pages, state, errors, the event log, i18n and accessibility |
| [Build and test](docs/build-and-test.md) | How Gradle builds the frontend, the tests, the architecture rules and coverage |

## Known gaps and open questions

These are gaps and inconsistencies found in the code and accepted for now. Throughout these documents, reasoning marked *(inferred)* is a reading of the code rather than a stated intent, so treat it as a question to check.

### Before real payment

1. **A payment the processor can't explain holds the checkout.** When paying fails, checkout asks the processor whether money was taken and voids any hold left on the card. If the money was taken after all, its capture's webhook finishes the sale at once. But if the processor can't answer, the checkout stays completing until recovery settles it, 5 minutes later as in item 2, so the shopper can't try again until then. That's the price of never forgetting a hold. A processor that stays down longer keeps the hold until it's back.
2. **A checkout that stops before its money is taken takes 5 minutes to recover.** A request that stops after the money is taken is finished from the capture's webhook, as soon as the `sales-from-payment-webhooks` subscription reads it. But one that stops before capturing leaves no webhook to say so, so `recoverCompletions` voids any hold on the card and reopens the checkout only once it began paying 5 minutes ago, and until then its cart and stock are held. A request that really is still paying after 5 minutes would be treated as stopped *(inferred: nothing here is that slow, but a real processor's slowest call would set the wait)*.
3. **Holding stock across products isn't atomic.** A reservation holds product by product, so another shopper can see stock held for a moment by a reservation that's about to find a shortage and give it back. A reservation that stops part way gives its stock back when its holds run out, and the sweep records it.
4. **A release that stops part way leaves holds behind.** The sweep only reads reservations that are holding or held, so one recorded as released with some holds left keeps them until it's released again. They stop counting once they run out, so no stock is lost, but they stay among the product's holds. A pin or unpin that stops part way happens while a checkout is being paid for, so the recovery in item 2 finishes it.
5. **`/admin` has no authentication**, and the server listens on all interfaces. `adminRoutes` keeps every admin route in one place for when that changes. `/internal`, where nodes send each other saves, has none either, so only the other nodes may be able to reach it.
6. **Deleting a product would leave a cart that can't be fixed.** Cart and checkout operations report every missing product as a 409 `PRODUCTS_NOT_FOUND` before anything is reserved or charged, but the shop can't then show the cart, so the shopper can't remove those items. Adding deletion would need a way to show such lines as unavailable, or to retire products instead.

### Behaviour worth confirming

7. **Two starts at once can briefly answer `CHECKOUT_IN_PROGRESS`.** The loser of a race to reserve finds the winner's checkout once it's recorded, but in the moment between the winner reserving and recording it there's nothing to return, so the loser asks the client to try again rather than waiting.
8. **The UI doesn't react to other clients' changes.** The cart and availability only refresh after the user's own actions or on page load, although the SSE stream carries what's needed.

### Events and logging

9. **`api.Event` and `LogEvent` are kept in step by hand**, as are `ApiError` and `apiError.ts`. Each side's compiler catches a missing case on its own side, but nothing checks that the two match.
10. **The event stream and the logs have no overall order.** Each aggregate's events are in order, but topics and partitions interleave, such as a `StockReceived` before its `ProductCreated`. A client connecting to `/events` gets up to 60 recent events, 5 from each partition of six topics, in no order across them. Each event's `createdAt` shows when it happened.
11. **A report that the operations topic can't take goes to logback instead.** Losing it mustn't fail a request, so `TopicServiceLog` catches the failure. In memory a publish can't fail, but with a broker this is where an outage would show. The operations topic also keeps only the newest 10,000 records in each partition, so a logger that falls further behind skips the rest.
12. **Failures outside the services aren't on any topic, by design.** A malformed ID or body gets its 400 before any service runs. Ktor logs its own errors.

### Build

13. **Gradle warns that the Kotlin Gradle plugin was loaded multiple times.** It may be because `commerce-app` applies the Ktor plugin and `commerce-http` the Node plugin, so each subproject gets its own plugin classpath *(inferred)*. Nothing has broken from it so far.

### Returns

14. **A refused refund needs a person.** `ReturnRefundFailed` ends a return with its items back in stock and no money returned. Nothing alerts anyone beyond the order's status and the logged event.
15. **Returned items go straight back on sale**, with no inspection step.

### Bounded contexts

16. **A start that stops between reserving and recording its checkout holds stock until the cart starts again.** The cart's next start finds the reservation with no checkout, and if it was asked for more than a minute ago, releases it and reserves again. Until then, or until it expires, other shoppers can't have that stock. A sweep of reservations that no checkout claims would free it sooner, at the cost of an index from each reservation to its checkout. A start that stops one step later, after recording its checkout but before holding the cart, is repaired by the next start or attempt to pay, which holds the cart or ends the checkout, as [Checkout](docs/checkout.md) explains.
17. **Services still use other contexts' repositories.** `SourceRulesTest` keeps each context's domain to what [the context map](docs/contexts.md) allows, but `CartService` and `CheckoutService` read the catalog and inventory directly. Ports owned by sales, with adapters in infrastructure, would close this, at the cost of a translation layer for every call.

### Choreography

18. **Kafka and Redis come together.** A restart reads only what came after the store's positions. Kafka and Redis are set together or not at all: topics in memory start empty, so Redis would copy nothing, and the claims that fence a node off from partitions it lost are kept in Redis, since claims in memory would start again below those already in the topics. In memory, nothing survives a restart. A copy that gets ahead of its topics, such as Redis kept while Kafka's volume is deleted, isn't noticed: reset both together.
19. **A dead letter waits for a person.** An event that fails 10 times is set aside so the rest can go on, and recorded as a `DeadLetter` on the dead-letters topic, which the Subscriptions view lists. Nothing replays one on its own, since a record that failed ten times would most likely fail again, so it waits until someone replays or dismisses it, and nothing alerts anyone beyond the count. A consumer's attempts at a record are kept in memory, so they start again after a restart. See [Dead letters](docs/processes.md#dead-letters).
20. **A long outage makes dead letters.** A failing event is retried with a delay that doubles up to 30 seconds, and becomes a dead letter after 10 attempts, about 80 seconds in. A refund waiting on a processor that's down for longer becomes one, and is replayed by hand once the processor is back, as in item 19. A translation that can't reach the sales topic for as long becomes one too, so a paid checkout's stock isn't sold, or a return's refund asked for, until it's replayed.
21. **Views lag behind the request that changed them.** A return comes back `STARTED`, and a paid checkout's stock shows as held rather than sold for a moment. The admin's orders reload while a return is unfinished, but other views don't.
22. **A rebuild holds up live sales.** `readAll` streams the topic a batch at a time, so the events needn't fit in memory, but the rebuild holds the report's lock until it has read them all, so the subscription waits, and it holds every product's sales at once, which is no more than the catalog.
23. **A subscription's latest error is only on the node that hit it.** Each node handles the partitions it owns, and a consumer's attempts at a record and its latest error are kept in that node's memory, so the Subscriptions view on one node shows only its own errors, though it shows every partition's progress. When a partition moves, its new owner carries on from what the group committed, so a record handled but not yet committed is handled again, which every handler allows for.
24. **Schemas have no registry.** On Kafka, each record carries a fingerprint of the schema it was written with. A reader knows every version of each schema that `recordSchemas` has recorded, and `SchemaHistoryTest` refuses a change that the current schema couldn't read old records with. That only holds while every context is built from the same IDL. Separately deployed services would want a schema registry, such as Apicurio, to share schemas between them. A record that can't be read is retried and then becomes a dead letter, and the event log in the UI leaves it out and reports `EventDecodeFailed`. In memory, nothing is written down, so nothing checks a change at all.
25. **The fake processor's webhooks are its own records.** A real vendor keeps its own database and delivers webhooks over HTTP, at least once and sometimes out of order. Here the processor saves each call as the webhook it sends, straight to the topic, so it's delivered once, in order, as soon as it's saved, which is kinder than the real thing. A webhook only reaches the topic, never sales directly.
26. **The Kafka log commits after every record.** Acknowledging a record waits for the broker to record the group's new place. That keeps redelivery after a crash to one record, at the cost of a round trip each, where committing a batch would be faster.
27. **There's no way to find one product among many.** The admin's products come a page at a time in SKU order, so finding one means paging through to it. A real catalog would want a search by SKU or name.
28. **Some reads still return everything.** A product's past versions and its history are rebuilt from its creation, so they grow with its edits, where a cart replays only what's after its snapshot. Products would need snapshots of their own if one were edited very often. See [How aggregates are stored](docs/domain.md#how-aggregates-are-stored). `findOpen` looks through every checkout for the cart's, where a database would use an index.
29. **Every save and every read reads its topic.** A save waits until the projection has read its event back from the topic, and a read first brings the copy up to the topic's end, so that a context hearing of a change sees it in the copy it reads. On Kafka that's a seek, a request for the end offsets and a fetch on the kept reader, so a checkout's dozen saves take a few hundred milliseconds more than writing alone, and each read a few milliseconds. Every save also reads its partition's latest claim from Redis, so that a node that has lost its partition can't count its write as saved. With more than one node, a read of another node's partition asks that node to catch up first, which is a request to it, and a list asks every other node. Saves and reads waiting together share a run. A record the broker has confirmed can still show a moment later to a reader *(inferred)*, so a handler can now and then read a copy just short of what it heard of, and its event is tried again a moment later.
30. **Several servers can run, with what [Running as a cluster](docs/cluster.md) leaves open.** Each node owns some of the partitions, and only the owner saves the entities in them: a save, a stock change or a payment call is sent to the owner, and a read asks it to catch up its copy first. A node claims each partition it takes over in Redis, which gives it an epoch, and writes a claim marker to every topic. Readers leave out what an older epoch writes after that, and the copy in Redis is fenced by epoch, so a node that lost a partition without knowing can't change what anyone reads. Whatever is checked or looked up together is kept in one partition, by choosing new IDs there. Each node handles its own partitions' events and logs, and one node runs the sweeps. `./start-cluster.sh` runs three servers behind a balancer. What's left open:
    - **One node sweeps.** Expiry, recovery and cart snapshots run on whichever node owns partition `p0`, which is enough while one node keeps up with them.
    - **The revenue total on the admin page is a moment behind** other nodes' sales, since each node reads their counts from the store every 2 seconds.
    - **The partition count is fixed at 12**, which is also the most nodes that can share the work, since keys would move if it changed.
    - **A node that crashes holds requests up for about 10 seconds.** Its partitions move once its session with the broker runs out, and requests for them wait until then. A node that stops cleanly hands them over at once.
31. **A change in what an event means isn't caught.** `SchemaHistoryTest` refuses a schema that can't read older records, and a record that can't be read becomes a dead letter that a later version can replay. But a field whose meaning changes while its shape stays the same reads without complaint, so nothing fails and there's nothing to replay. A change in meaning needs a new event, or a new version of it, that a mapping can turn the old one into, never a reused field.
32. **Replaying `product-sales` does nothing.** The sales read model passes over any record at or before where it has got to, so a replayed one is passed over and recorded as replayed. Rebuilding the sales is its replay.
33. **A dead letter that can't be recorded is only in the logs.** The log has already moved past the record when the subscription records it, so if the dead-letters topic can't take it, the subscription reports `DeadLetterRecordFailed` beside `EventDeadLettered`, and the record has to be found from those.
34. **The live event log can show a write that was fenced off.** `follow` starts near each partition's end without knowing which claim is in force there, so until it reads a claim marker it can show a record that a node wrote after losing its partition, which every other reader leaves out. A claim marker also counts toward a subscription's backlog until its next poll moves past it.
