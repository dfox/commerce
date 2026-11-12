# Plan

This file holds everything that isn't built yet: work in progress, what's planned or proposed, what's out of scope, and the known gaps in what exists. `README.md` and `docs/` describe only what the application does now, so when an item here is done, it leaves this file and its result goes into the docs.

## How to work from this file

This section is for agents as much as people. Read it, and the base prompt in `CLAUDE.md`, before starting on an item.

**Every item has a number**, such as #30, and a status. Numbers are never reused, so a reference to one stays unambiguous. The next free number is **#41**.

| Status | Meaning | What an agent does |
|---|---|---|
| **In progress** | Being built, possibly over several sessions | Carry on from the item's checklist, ticking steps off as they're done |
| **Planned** | The direction is decided, but nothing is built | Build it when asked, following the decisions in the item |
| **Proposed** | An idea that hasn't been agreed | Don't build it. Discuss it when asked, and record what's decided |
| **Open** | A problem worth fixing, with no fix decided | Fix it when asked. If the item gives a direction, start there, and ask if the fix needs a decision the item doesn't make |
| **Accepted** | A trade-off kept on purpose | Don't fix it unless asked. Keep it true when changing nearby code, and update it if a change makes it better or worse |
| **To confirm** | Behaviour whose intent isn't known | Ask before changing it |
| **Out of scope** | Decided against | Don't build it, and avoid choices that would make it harder later. If a task seems to need it, ask |

Statuses were first given when this file was made from the README's list of gaps. Where the README didn't say whether a gap was meant to be fixed, the status is a reading of it *(inferred)*.

**Starting an item.** Only take on an item the user has asked for. Read the documents it links to. If the work will take more than one session, or more than a few steps, move it to [In progress](#in-progress) first, with a checklist of steps, so that a session that stops part way can be picked up by another.

**Recording decisions.** When the user decides something about an item, write it into the item under **Decisions**, with the date, such as *2026-11-12: one node sweeps, rather than each its own partitions*. Decisions are what a later agent can't work out from the code.

**Finishing an item.** Delete it from this file rather than marking it done: the docs describe the result, and git keeps the history. Update `README.md` and `docs/` to describe what now exists, and run `./gradlew check`. If a gap is only made smaller, rewrite it to say what's left.

**Finding a gap.** Anything found but not fixed gets a new item, with the next free number, in the section for its area. Update the next free number above. Say what happens, why it matters, and any direction for a fix.

**Each item says:**

- **Status** and **area**, on the line under its heading.
- **What happens**, in the body: the behaviour as it is, and why it matters.
- **Direction**, if there is one: how it could be fixed, and at what cost.
- **Decisions**, if any have been made.

## In progress

### #40. Split the infrastructure out of commerce-app

**In progress** · Build

`commerce-app` holds two different things. One is the infrastructure: the repositories that save to topics, the subscriptions and translators, the cluster's routing, the fake payment processor, the periodic jobs and the sales read model. The other is what puts the application together: `Dependencies`, `Fixtures`, `EventLogger` and `main`. Because they share a module, nothing stops a repository from reaching for `Dependencies`, or for Kafka, Redis or Netty directly, and the repository and service tests sit beside `ServerTest` and the restart tests, so a change to one repository retests the whole application.

**Direction.** A new module, `commerce-infrastructure`, takes everything under `io.dfox.commerce.infrastructure` and its tests. `commerce-app` keeps `Dependencies`, `Fixtures`, `EventLogger`, `main`, `logback.xml`, and the tests that need them: `ServerTest`, `EventsTest`, `EventLoggerTest`, `RestartTest`, `RedisRestartTest`, `ClusterTest`, `ClusterOnKafkaTest`, `StoreCodecsTest` and `SourceRulesTest`. Packages don't change. The name matches the package, as `commerce-messaging` and `commerce-store` do theirs, though those are infrastructure too; `commerce-adapters` would fit the port and adapter wording `docs/` already uses for `EventLog` and `Store`. Three pieces of code don't move cleanly:

- `JsonMessages` copies `commerceObjectMapper` from `commerce-http`, so moving it as it is would put the infrastructure on top of the routes. It could build its own mapper with `jacksonObjectMapper()`, adding the `Uuid` and `Instant` string serializers to the module it already registers. The log and the API would then each say how they write those two types.
- `StoreCodecs` implements `commerce-redis`'s `StoreCodec`. If it stays in `commerce-app`, in the `io.dfox.commerce` package beside `Dependencies`, the new module needs neither Kafka nor Redis, and `commerce-app` is the only place that picks them. Its test already builds a `Dependencies`.
- `nodeRoutes` is a Ktor `Route`. Keeping it in `infrastructure.cluster` beside `HttpNodeTransport` keeps both ends of a node request together, at the cost of `api(ktorLibs.server.core)` in the new module. It could move to `commerce-app` beside `main` instead.

**Decisions.**

- *2026-11-12:* the module is `commerce-infrastructure`. `JsonMessages` builds its own mapper, `StoreCodecs` stays in `commerce-app` in the `io.dfox.commerce` package, and `nodeRoutes` stays in `infrastructure.cluster`, with the new module depending on Ktor's server core.

Steps:

- [ ] Add the module to `settings.gradle.kts`, before `commerce-http`, with a build file that depends on `commerce-core`, `commerce-messaging`, `commerce-avro` and `commerce-store`, `api` only for what its public types expose.
- [ ] Move the main sources with `git mv`, and make the changes decided above.
- [ ] Move the tests that don't need `Dependencies` or `Fixtures`. Helpers that tests left in `commerce-app` still use, such as `RecordingServiceLog` or `FailingLog`, go in the new module's `testFixtures`.
- [ ] Trim `commerce-app`'s dependencies to what it still uses, and reword the comment on its coverage report, which says the services are tested there.
- [ ] Update the module tables in `README.md` and `CLAUDE.md`, the infrastructure and tests prompts in `CLAUDE.md`, and `docs/build-and-test.md`.
- [ ] Run `./gradlew check`, and `./start-cluster.sh` to see the cluster still starts.


## Planned and proposed

### #35. Hide clustering from the repositories

**Proposed** · Infrastructure

Eight repositories (cart, checkout, order, product, reservation, restock, refund and dead letter) each write the same two lines: `save` calls `saveAtOwner` with a `saveHere` function, and `requests` adds `saveRequest` with the same `saveHere`. The two must match, and a repository that left out `requests` would still save on one node but fail in a cluster.

**Direction.** Give `EventSourcedRepository` the Avro mapping and the repository's error family as constructor arguments, and an abstract `decideSave(event): Result<Unit, F>` that checks and records a save under the aggregate's lock. The base then owns a public `save`, which sends the save to its owner or makes it here, and registers the save path in `requests` itself. A repository's `save` is then inherited, and implements its domain interface, so nothing in it mentions owners or nodes. Restock saves only `StockRestocked`, so it keeps a one-line `save` that calls the base's. Inventory's `change` and the payment processor's calls aren't saves of an event, so they'd keep their own routing, or share a smaller helper that runs a request at a key's owner. A decorator for each repository would hide clustering too, but would move the code into eight new classes rather than remove it. `docs/cluster.md` describes `saveAtOwner`, and would need updating.

### #36. Product search

**Planned** · Catalog

The admin's products come a page at a time in SKU order, so finding one means paging through to it. A real catalog would want a search by SKU or name.

**Decisions.**

- *2026-11-10:* search goes in OpenSearch, as a read model built from the products topic, which can be thrown away and rebuilt like the sales. Kafka stays the record of truth, so OpenSearch never holds anything that can't be rebuilt from a topic, and there's no second write or outbox to keep in step.
- *2026-11-10:* postponed. Redis keeps the repositories' copies, so OpenSearch is only for search.

## Out of scope

### #1. Real payment

**Out of scope** · Payments

`FakePaymentProcessor` decides each payment from a test card's token, and no money moves. It saves each call as the one webhook it sends, straight to the topic, so a webhook is delivered once, in order, as soon as it's saved. A real vendor keeps its own database and delivers webhooks over HTTP, at least once and sometimes out of order. A webhook only reaches the topic, never sales directly, so a real endpoint would put it there.

### #2. A database

**Out of scope** · Storage

Kafka is the store: every aggregate is saved as its events in its topic. Redis keeps the repositories' copy of the topics, with how far through each it has got, so a restart carries on from there. Run in memory, a restart resets everything. Search goes in OpenSearch (#36), never as a record of truth.

### #3. Users and authentication

**Out of scope** · HTTP

There is one seeded cart, and its ID is hard-coded in `App.tsx`. `/admin` has no authentication, since this is a demonstration, and the server listens on all interfaces. `adminRoutes` keeps every admin route in one place for when that changes. `/internal`, where nodes send each other saves, has none either, so only the other nodes may be able to reach it, which `cluster/nginx.conf` sees to for the balancer.

**Decisions.** *2026-11-09:* not yet, though authentication for `/admin` may come later.

### #4. Deleting products

**Out of scope** · Catalog

Products must never be deletable. Carts and reservations refer to products, so they stay, and removing all of a product's stock stops new sales. Cart and checkout operations report a missing product as a 409 `PRODUCTS_NOT_FOUND` before anything is reserved or charged, but the shop couldn't then show the cart, so a shopper couldn't remove the item. If deleting were ever wanted, such lines would need showing as unavailable, or products would need retiring instead.

### #5. Notices pushed to shoppers when a product changes

**Out of scope** · Sales

The cart shows what changed about each product since it was added, worked out when the cart is read, so nothing has to react when a product is edited. Orders don't record product versions either.

### #6. Discounts, tax, shipping and other currencies

**Out of scope** · Sales

A checkout's total is its unit prices times its quantities, in USD.

## Known gaps

### Payment and checkout

#### #7. A payment the processor can't explain holds the checkout

**Accepted** · Payments

When paying fails, checkout asks the processor whether money was taken and voids any hold left on the card. If the money was taken after all, its capture's webhook finishes the sale at once. But if the processor can't answer, the checkout stays completing until recovery settles it, 5 minutes later as in #8, so the shopper can't try again until then. That's the price of never forgetting a hold. A processor that stays down longer keeps the hold until it's back. See [Checkout](docs/checkout.md).

#### #8. A checkout that stops before its money is taken takes 5 minutes to recover

**Accepted** · Sales

A request that stops after the money is taken is finished from the capture's webhook, as soon as the `sales-from-payment-webhooks` subscription reads it. But one that stops before capturing leaves no webhook to say so, so `recoverCompletions` voids any hold on the card and reopens the checkout only once it began paying 5 minutes ago, and until then its cart and stock are held. A request that really is still paying after 5 minutes would be treated as stopped *(inferred: nothing here is that slow, but a real processor's slowest call would set the wait)*.

#### #9. Two starts at once can briefly answer `CHECKOUT_IN_PROGRESS`

**To confirm** · Sales

The loser of a race to reserve finds the winner's checkout once it's recorded, but in the moment between the winner reserving and recording it there's nothing to return, so the loser asks the client to try again rather than waiting.

#### #10. A start that stops between reserving and recording its checkout holds stock until the cart starts again

**Open** · Sales, inventory

The cart's next start finds the reservation with no checkout, and if it was asked for more than a minute ago, releases it and reserves again. Until then, or until it expires, other shoppers can't have that stock. A start that stops one step later, after recording its checkout but before holding the cart, is repaired by the next start or attempt to pay, which holds the cart or ends the checkout. See [Checkout](docs/checkout.md).

**Direction.** A sweep of reservations that no checkout claims would free the stock sooner, at the cost of an index from each reservation to its checkout.

### Inventory

#### #11. Holding stock across products isn't atomic

**Accepted** · Inventory

A reservation holds product by product, so another shopper can see stock held for a moment by a reservation that's about to find a shortage and give it back. A reservation that stops part way gives its stock back when its holds run out, and the sweep records it. See [Concurrency](docs/concurrency.md).

#### #12. A release that stops part way leaves holds behind

**Accepted** · Inventory

The sweep only reads reservations that are holding or held, so one recorded as released with some holds left keeps them until it's released again. They stop counting once they run out, so no stock is lost, but they stay among the product's holds. A pin or unpin that stops part way happens while a checkout is being paid for, so the recovery in #8 finishes it.

### Returns

#### #13. A refused refund needs a person

**Accepted** · Returns

`ReturnRefundFailed` ends a return with its items back in stock and no money returned. Nothing alerts anyone beyond the order's status and the logged event. See [Returns](docs/returns.md).

#### #14. Returned items go straight back on sale

**Accepted** · Returns, inventory

There's no inspection step.

### Messaging and choreography

#### #15. Kafka and Redis come together

**Accepted** · Infrastructure

A restart reads only what came after the store's positions. Kafka and Redis are set together or not at all: topics in memory start empty, so Redis would copy nothing, and the claims that fence a node off from partitions it lost are kept in Redis, since claims in memory would start again below those already in the topics. In memory, nothing survives a restart. A copy that gets ahead of its topics, such as Redis kept while Kafka's volume is deleted, isn't noticed: reset both together.

#### #16. A dead letter waits for a person

**Accepted** · Messaging

An event that fails 10 times is set aside so the rest can go on, and recorded as a `DeadLetter` on the dead-letters topic, which the Subscriptions view lists. Nothing replays one on its own, since a record that failed ten times would most likely fail again, so it waits until someone replays or dismisses it, and nothing alerts anyone beyond the count. A consumer's attempts at a record are kept in memory, so they start again after a restart. See [Dead letters](docs/processes.md#dead-letters).

#### #17. A long outage makes dead letters

**Accepted** · Messaging

A failing event is retried with a delay that doubles up to 30 seconds, and becomes a dead letter after 10 attempts, about 80 seconds in. A refund waiting on a processor that's down for longer becomes one, and is replayed by hand once the processor is back, as in #16. A translation that can't reach the sales topic for as long becomes one too, so a paid checkout's stock isn't sold, or a return's refund asked for, until it's replayed.

#### #18. Views lag behind the request that changed them

**Accepted** · Messaging, frontend

A return comes back `STARTED`, and a paid checkout's stock shows as held rather than sold for a moment. The admin's orders reload while a return is unfinished, but other views don't.

#### #19. A rebuild holds up live sales

**Open** · Reporting

`readAll` streams the topic a batch at a time, so the events needn't fit in memory, but the rebuild holds the report's lock until it has read them all, so the subscription waits, and it holds every product's sales at once, which is no more than the catalog. See [Events](docs/events.md#sales-a-read-model-that-can-be-rebuilt).

#### #20. A subscription's latest error is only on the node that hit it

**Accepted** · Messaging, cluster

Each node handles the partitions it owns, and a consumer's attempts at a record and its latest error are kept in that node's memory, so the Subscriptions view on one node shows only its own errors, though it shows every partition's progress. When a partition moves, its new owner carries on from what the group committed, so a record handled but not yet committed is handled again, which every handler allows for.

#### #21. The Kafka log commits after every record

**Open** · Messaging

Acknowledging a record waits for the broker to record the group's new place. That keeps redelivery after a crash to one record, at the cost of a round trip each, where committing a batch would be faster.

**Direction.** Batching acknowledgements would let a crash repeat a run of records. Translators rely on a repeated integration event coming straight after the first copy, so `product-sales` would need to remember more than the last sale or refund it counted in each partition. See [Translating a change for other contexts](docs/processes.md#translating-a-change-for-other-contexts).

#### #22. Replaying `product-sales` does nothing

**Accepted** · Reporting

The sales read model passes over any record at or before where it has got to, so a replayed one is passed over and recorded as replayed. Rebuilding the sales is its replay.

#### #23. A dead letter that can't be recorded is only in the logs

**Accepted** · Messaging

The log has already moved past the record when the subscription records it, so if the dead-letters topic can't take it, the subscription reports `DeadLetterRecordFailed` beside `EventDeadLettered`, and the record has to be found from those.

### Schemas and events

#### #24. Schemas have no registry

**Accepted** · Avro

On Kafka, each record carries a fingerprint of the schema it was written with. A reader knows every version of each schema that `recordSchemas` has recorded, and `SchemaHistoryTest` refuses a change that the current schema couldn't read old records with. That only holds while every context is built from the same IDL. A record that can't be read is retried and then becomes a dead letter, and the event log in the UI leaves it out and reports `EventDecodeFailed`. In memory, nothing is written down, so nothing checks a change at all.

**Direction.** Separately deployed services would want a schema registry, such as Apicurio, to share schemas between them.

#### #25. A change in what an event means isn't caught

**Accepted** · Avro, domain

`SchemaHistoryTest` refuses a schema that can't read older records, and a record that can't be read becomes a dead letter that a later version can replay. But a field whose meaning changes while its shape stays the same reads without complaint, so nothing fails and there's nothing to replay. A change in meaning needs a new event, or a new version of it, that a mapping can turn the old one into, never a reused field.

#### #26. The event stream and the logs have no overall order

**Accepted** · Events

Each aggregate's events are in order, but topics and partitions interleave, such as a `StockReceived` before its `ProductCreated`. A client connecting to `/events` gets up to 60 recent events, 5 from each partition of six topics, in no order across them. Each event's `createdAt` shows when it happened.

#### #27. A report that the operations topic can't take goes to logback instead

**Accepted** · Events

Losing it mustn't fail a request, so `TopicServiceLog` catches the failure. In memory a publish can't fail, but with a broker this is where an outage would show. The operations topic also keeps only the newest 10,000 records in each partition, so a logger that falls further behind skips the rest.

#### #28. Failures outside the services aren't on any topic

**Accepted** · HTTP

A malformed ID or body gets its 400 before any service runs. Ktor logs its own errors.

#### #29. The live event log can show a write that was fenced off

**Open** · Events, cluster

`follow` starts near each partition's end without knowing which claim is in force there, so until it reads a claim marker it can show a record that a node wrote after losing its partition, which every other reader leaves out. A claim marker also counts toward a subscription's backlog until its next poll moves past it. See [Running as a cluster](docs/cluster.md#fencing-a-node-that-doesnt-know-it-lost-its-partitions).

### Performance and cluster

#### #30. Several servers can run, with some limits

**Accepted** · Cluster

Each node owns some of the partitions, and only the owner saves the entities in them. See [Running as a cluster](docs/cluster.md). What's left open:

- **One node sweeps.** Expiry, recovery and cart snapshots run on whichever node owns partition `p0`, which is enough while one node keeps up with them.
- **The revenue total on the admin page is a moment behind** other nodes' sales, since each node reads their counts from the store every 2 seconds.
- **The partition count is fixed at 12**, which is also the most nodes that can share the work, since keys would move if it changed.
- **A node that crashes holds requests up for about 10 seconds.** Its partitions move once its session with the broker runs out, and requests for them wait until then. A node that stops cleanly hands them over at once.

#### #31. Every save and every read reads its topic

**Accepted** · Infrastructure

A save waits until the projection has read its event back from the topic, and a read first brings the copy up to the topic's end, so that a context hearing of a change sees it in the copy it reads. On Kafka that's a seek, a request for the end offsets and a fetch on the kept reader, so a checkout's dozen saves take a few hundred milliseconds more than writing alone, and each read a few milliseconds. Every save also reads its partition's latest claim from Redis, so that a node that has lost its partition can't count its write as saved. With more than one node, a read of another node's partition asks that node to catch up first, which is a request to it, and a list asks every other node. Saves and reads waiting together share a run. A record the broker has confirmed can still show a moment later to a reader *(inferred)*, so a handler can now and then read a copy just short of what it heard of, and its event is tried again a moment later. See [Processes](docs/processes.md).

#### #32. Some reads still return everything

**Open** · Catalog, sales

A product's past versions and its history are rebuilt from its creation, so they grow with its edits, where a cart replays only what's after its snapshot. `findOpen` looks through every checkout for the cart's, where a database would use an index. See [How aggregates are stored](docs/domain.md#how-aggregates-are-stored).

**Direction.** Products would need snapshots of their own, every so many versions, if one were edited very often.

### Bounded contexts

#### #33. Services still use other contexts' repositories

**Accepted** · Services

`SourceRulesTest` keeps each context's domain to what [the context map](docs/contexts.md) allows, but `CartService` and `CheckoutService` read the catalog and inventory directly.

**Direction.** Ports owned by sales, such as "what's available", with adapters in infrastructure, would close this, at the cost of a translation layer for every cross-context call.

### Frontend and API

#### #34. The UI doesn't react to other clients' changes

**Open** · Frontend

The cart and availability only refresh after the user's own actions or on page load, although the SSE stream carries what's needed. Notices pushed to shoppers are out of scope (#5). Whether reloading what's on the page, when an event about it arrives, counts as one is for the user to say.

#### #37. Wire types and their frontend mirrors are kept in step by hand

**Open** · HTTP, frontend

`api.Event` is mirrored by `LogEvent` in `EventLog.tsx`, `ApiError` and `FieldProblem` by `frontend/src/apiError.ts`, and `api.ProductChange` by `frontend/src/productChange.ts`. Each side's compiler catches a missing case on its own side, but nothing checks that the two match.

**Direction.** Generating the TypeScript types from the Kotlin ones, or a test that compares them, would catch a mismatch.

### Build

#### #38. Gradle warns that the Kotlin Gradle plugin was loaded multiple times

**To confirm** · Build

It may be because `commerce-app` applies the Ktor plugin and `commerce-http` the Node plugin, so each subproject gets its own plugin classpath *(inferred)*. Nothing has broken from it so far.
