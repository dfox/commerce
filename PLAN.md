# Plan

This file holds everything that isn't built yet: work in progress, what's planned or proposed, what's out of scope, and the known gaps in what exists. `README.md` and `docs/` describe only what the application does now, so when an item here is done, it leaves this file and its result goes into the docs.

## How to work from this file

This section is for agents as much as people. Read it, and the base prompt in `CLAUDE.md`, before starting on an item.

**Every item has a number**, such as #30, and a status. Numbers are never reused, so a reference to one stays unambiguous. The next free number is **#65**.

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

#### #58. Drop the in-memory log, store and search index

**In progress** · Infrastructure, tests

The application runs on Kafka, Redis and OpenSearch, or entirely in memory when `KAFKA_BOOTSTRAP_SERVERS` isn't set. Keeping both means two implementations of every port, defaults that quietly pick the in-memory one, such as each topic in `Topics` and each repository's store, and tests that run on a log that doesn't behave like Kafka, where every record is ready at once.

**Decisions.** *2026-11-13: run only on Kafka, Redis and OpenSearch, and drop `InMemoryEventLog`, `InMemoryStore` and `InMemorySearchIndex`, so there's one way of running.* *2026-11-13: every test runs on the real servers, in Testcontainers, rather than keeping the in-memory versions as test fixtures.* *2026-11-13: keep the ports, `EventLog`, `Store` and `SearchIndex`, so infrastructure still sees only them, and a test fake can wrap a real one.* So `commerce-infrastructure`'s tests need test dependencies on the Kafka, Redis and OpenSearch modules' test fixtures, while its main code still doesn't.

Before starting, `./gradlew check` took about 2.5 to 3 minutes. On the shared containers, a test that opens every topic, with one or two partitions, takes 0.7 to 0.9 seconds before it does anything, 3 seconds with twelve, and building the application on them 0.3 more. Seeding the small shop takes about 0.85 seconds, and a first cart change 0.1, where in memory both are a few milliseconds. `commerce-infrastructure` has 394 tests, so run one after another they'd take 8 to 10 minutes *(inferred)*, unless tests open only the topics they use and test classes run in parallel.

- [x] Test support. Tests run on JUnit 5, with test classes in parallel and a 2 minute timeout for each test. `TestLogs` in `commerce-kafka`'s fixtures opens a test's own logs, each topic made when first asked for, with two partitions. `RedisTestServer.store` and `OpenSearchTestServer.index` give a store and an index of their own. `TestServers` in `commerce-infrastructure`'s fixtures puts them together for a test, which closes it in an `@AfterTest`, with helpers such as `servers.cartRepository()`. `runUntilSettled` goes by the backlog, and `runWhenReady` runs a subscription once there's something to do. Only one module's tests run at a time, held by the `TestRuns` build service, since two modules each starting their containers on a laptop starved the broker until it fenced itself. `TestServers` starts Redis and OpenSearch as it's made, so a test's own time limit doesn't include starting them, and `KafkaEventLog.close` closes every group's consumer it made, which tests had left open, about 2,000 of them, until the test JVM ran out of memory.
- [x] Move `commerce-infrastructure`'s tests onto the real servers, and stop the repositories defaulting to the in-memory log and store. Its 394 tests take about 4 minutes, against seconds in memory. Tests that ran a subscription once straight after publishing now wait with `runWhenReady` or `runUntilSettled`, a test that checked a snapshot was the same object now counts the events read instead, and a test of keys in different partitions finds keys that are, since Kafka hashes keys differently.
- [ ] Move `commerce-app`'s tests, such as `ServerTest`, `StoreCodecsTest` and the restart and cluster tests
- [ ] Hold each port's contract only against the real one, and delete `InMemoryEventLogTest`, `InMemoryStoreTest` and the in-memory search index's test
- [ ] Remove the in-memory implementations, the defaults that pick them in `Topics`, the repositories and `Dependencies`, and the fallback in `main.kt`, so `./gradlew run` needs the servers, as `./start.sh` starts them
- [ ] Update `README.md`, `docs/` and the stack and test instructions in `CLAUDE.md`
- [ ] `./gradlew check`, and compare how long it takes

## Planned and proposed

Nothing planned or proposed.

## Out of scope

### #1. Real payment

**Out of scope** · Payments

`FakePaymentProcessor` decides each payment from a test card's token, and no money moves. It saves each call as the one webhook it sends, straight to the topic, so a webhook is delivered once, in order, as soon as it's saved. A real vendor keeps its own database and delivers webhooks over HTTP, at least once and sometimes out of order. A webhook only reaches the topic, never sales directly, so a real endpoint would put it there.

### #2. A database

**Out of scope** · Storage

Kafka is the store: every aggregate is saved as its events in its topic. Redis keeps the repositories' copy of the topics, with how far through each it has got, so a restart carries on from there. Run in memory, a restart resets everything. The product search is in OpenSearch, as a read model that's built again from the products topic, never as a record of truth.

### #3. Users and authentication

**Out of scope** · HTTP

Every cart is a guest cart, made by `POST /carts`, and its random ID, which the shop keeps in `localStorage`, is all that lets someone use it. When users come, a cart could be claimed by whoever signs in. `/admin` has no authentication, since this is a demonstration, and the server listens on all interfaces. `adminRoutes` keeps every admin route in one place for when that changes. `/internal`, where nodes send each other saves, has none either, so only the other nodes may be able to reach it, which `cluster/nginx.conf` sees to for the balancer.

**Decisions.** *2026-11-09:* not yet, though authentication for `/admin` may come later. *2026-11-12:* shoppers get guest carts for now, rather than users.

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

#### #43. An expired cart stays in its topic

**Accepted** · Sales

A cart left for 30 days expires, and its copy in the store is removed. But the carts topic keeps its events, since Kafka can't drop one key's records, so the topic grows with every cart ever made. The store also keeps the version each cart expired at, so its ID can't be used again, which is one small value per expired cart. A cart whose snapshot was stored before carts recorded when they last changed isn't indexed until its next change, so it can't expire until then. See [Guest carts](docs/domain.md#guest-carts-and-how-they-expire).

**Direction.** If the topic's size mattered, carts could be written to a compacted topic as their whole state, rather than as events, at the cost of carts no longer being event sourced.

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

#### #15. Kafka, Redis and OpenSearch come together

**Accepted** · Infrastructure

A restart reads only what came after the store's positions. Kafka, Redis and OpenSearch are set together or not at all. OpenSearch has to be shared, since each node's subscription only indexes the products in its own partitions. As for Redis, topics in memory start empty, so Redis would copy nothing, and the claims that fence a node off from partitions it lost are kept in Redis, since claims in memory would start again below those already in the topics. In memory, nothing survives a restart. A copy that gets ahead of its topics, such as Redis kept while Kafka's volume is deleted, isn't noticed: reset them together. An OpenSearch index kept that way still finds products from before, which the services leave out, so pages come back with gaps until `reset.sh` deletes it.

#### #16. A dead letter waits for a person

**Accepted** · Messaging

An event that fails 10 times is set aside so the rest can go on, and recorded as a `DeadLetter` on the dead-letters topic, which the Subscriptions view lists. Nothing replays one on its own, since a record that failed ten times would most likely fail again, so it waits until someone replays or dismisses it, and nothing alerts anyone beyond the count. A consumer's attempts at a record are kept in memory, so they start again after a restart. See [Dead letters](docs/processes.md#dead-letters).

#### #17. A long outage makes dead letters

**Accepted** · Messaging

A failing event is retried with a delay that doubles up to 30 seconds, and becomes a dead letter after 10 attempts, about 80 seconds in. A refund waiting on a processor that's down for longer becomes one, and is replayed by hand once the processor is back, as in #16. A translation that can't reach the sales topic for as long becomes one too, so a paid checkout's stock isn't sold, or a return's refund asked for, until it's replayed.

#### #18. Views lag behind the request that changed them

**Accepted** · Messaging, frontend

A return comes back `STARTED`, and a paid checkout's stock shows as held rather than sold for a moment. A product just created takes a moment to be listed, since both product lists come from the search, and a renamed one can be found by its old name until the search catches up. The admin's orders reload while a return is unfinished, but other views don't.

#### #20. A subscription's latest error is only on the node that hit it

**Accepted** · Messaging, cluster

Each node handles the partitions it owns, and a consumer's attempts at a record and its latest error are kept in that node's memory, so the Subscriptions view on one node shows only its own errors, though it shows every partition's progress. When a partition moves, its new owner carries on from what the group committed, so a record handled but not yet committed is handled again, which every handler allows for.

#### #22. Replaying `product-sales` does nothing

**Accepted** · Reporting

The sales read model passes over any record at or before where it has got to, so a replayed one is passed over and recorded as replayed. Rebuilding the sales is its replay.

#### #23. A dead letter that can't be recorded is only in the logs

**Accepted** · Messaging

The log has already moved past the record when the subscription records it, so if the dead-letters topic can't take it, the subscription reports `DeadLetterRecordFailed` beside `EventDeadLettered`, and the record has to be found from those.

#### #48. A consumer of a log in memory copies its backlog on every poll

**Open** · Messaging

A consumer of `InMemoryEventLog` finds what to deliver by copying every record from the group's place to the end of the partition, and then keeps the first 100 it can deliver. A group that's behind copies its whole backlog on every poll, so catching up costs memory and time that grow with the square of the backlog. It shows when a subscription is stuck behind a failing record, or when `EventLogger` starts on a long topic. Kafka's consumer fetches a batch at a time, so only running in memory is affected, but that's the default.

**Direction.** Read the partition a batch at a time from the group's place, until `max` records can be delivered or the partition ends, so that claim markers, and what they fence off, are still passed over.

#### #53. `inventory-from-sales` handles about 40 events a second

**Open** · Messaging, inventory

In the load test that #51 describes, `inventory-from-sales` fell behind from 80 shoppers a second, and once they stopped it took a couple of minutes to clear about 5,000 events. It handles one event at a time, and each one makes several stock and reservation saves in turn, every one of them waiting for the projection. Requests don't wait for it. However, a paid checkout's stock shows as held rather than sold until it gets there, which is #18 made longer.

**Direction.** Handle events in different partitions at the same time, while each partition keeps its order, so a checkout's events still go one after another. Making the projection faster (#51) would help on its own.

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

#### #61. A node that joins late can leave a product unseeded

**Open** · Cluster

Each node seeds the products whose SKUs it owns, going through them again until its partitions stay the same for a whole pass, and every node tries every attribute (see [Running as a cluster](docs/cluster.md)). That covers nodes that start together. But once a node has finished its seed, it doesn't look again, so if a node joins later and the partitions are shared out again, a SKU can move to a finished node from one that hadn't reached it yet, and nobody seeds that product. It only matters on a first start, since a later one seeds again, and only when nodes start minutes apart *(inferred: not seen)*.

Saving a product doesn't check that its attributes exist, so a product seeded without its attribute, as happened before every node tried every attribute, makes `GET /admin/products` answer 500.

**Direction.** A node could seed a stream's products when it takes the stream over, rather than once as it starts. Saving a product could refuse an attribute that doesn't exist.

#### #31. Every save and every handler's read reads its topic

**Accepted** · Infrastructure

A save waits until the projection has read its event back from the topic, and a handler's read first brings the copy up to the topic's end, so that a context hearing of a change sees it in the copy it reads. Other reads take the copy as it is. On Kafka that's a seek, a request for the end offsets and a fetch on the reader kept for its partition, so a checkout's dozen saves take a few hundred milliseconds more than writing alone, and each handler's read a few milliseconds. Every save also reads its partition's latest claim from Redis, so that a node that has lost its partition can't count its write as saved. With more than one node, a handler's read of another node's partition asks that node to catch up first, which is a request to it, and a list asks every other node. Saves and reads of one stream waiting together share a run. A record the broker has confirmed can still show a moment later to a reader *(inferred)*, so a handler can now and then read a copy just short of what it heard of, and its event is tried again a moment later. See [Processes](docs/processes.md).

#### #32. Some reads still return everything

**Open** · Catalog, sales

A product's past versions and its history are rebuilt from its creation, so they grow with its edits, where a cart replays only what's after its snapshot. That's on the shopper's path as well as the admin's. Reading a cart finds each item's product as it was when it was added, with `findVersion`, for every item whose product has changed since, so a cart of 20 products that are edited often replays 20 histories each time it's read. The admin's history of a product loads every event at once, and isn't paged. See [How aggregates are stored](docs/domain.md#how-aggregates-are-stored).

**Direction.** Products would need snapshots of their own, every so many versions, if one were edited very often. Keeping each version under its own key would make `findVersion` one read, at the cost of a copy of the product for each edit.

#### #51. A repository brings its copy up to date one run at a time

**Accepted** · Infrastructure

Before every save of an aggregate, and every read a handler makes, its repository runs the projection, which asks Kafka for the end offsets, fetches what's new and writes it to Redis. A repository has one `projecting` mutex, so a run covers every partition the node owns, and runs take turns. A request that arrives during a run waits for it to end, and then for the next one. See [Processes](docs/processes.md).

In a load test on 2026-11-13, with the shoppers, Kafka, OpenSearch and Redis on one laptop, the shop kept up at 80 shoppers a second and fell behind at 120. Most requests that were slow were waiting for the projection. That's now about 100 to 300 ms at 120 shoppers a second, where a run takes about 90 ms. So a request waits longer than two runs would take, and the rest is probably the server queueing for a CPU on a machine whose eight cores are all busy *(inferred)*.

On 2026-11-14 we timed each step of a save on a cluster of three nodes, all on the same laptop as before, with a ramp of 10, 20, 30, 40 and 50 shoppers a second for 30 seconds each, run twice. The p95 of every request was about 1.3 seconds at 10, 3.3 at 20, 8 at 30, 11 to 13 at 40 and 18 at 50, and both runs agreed to within a sixth. Here's what a node's carts did, at the median:

| Shoppers a second | 10 | 20 | 30 | 40 |
|---|---|---|---|---|
| Waiting for the projection | 78 ms | 371 ms | 1.8 s | 2.1 s |
| A whole run | 46 ms | 131 ms | 524 ms | 623 ms |
| Runs in 30 seconds | 210 | 201 | 49 | 39 |
| Writing a batch to Redis | 28 ms | 66 ms | 371 ms | 262 ms |

From 30 a second the projection runs back to back, so a save waits for the runs ahead of it, which is all its wait. A run's parts add up to the whole, and no run was given up. Every part slows down together, Kafka and Redis included: a batch that takes 4 ms to write with the cluster idle takes ten times as long or more. From 20 a second the CPU was never idle, with 60 to 170 threads waiting to run on its eight cores, and 1.2 GB of memory had gone to swap. So the projection isn't stuck on any one step. Everything on the machine is waiting for a CPU, and the projection, which takes turns, shows it most.

A third run sampled each process's CPU every 5 seconds. From 20 shoppers a second the eight cores were full, and the three nodes had about 4.3 of them at every rate after that. The rest went to the shoppers (1.1 cores), Docker's port proxies for Kafka, Redis and the balancer (about 0.7 between them, against Redis's own 0.15), Kafka (0.6), OpenSearch (0.6) and nginx. The nodes are expensive too: at 10 a second they used 4.2 cores for about 60 requests a second, roughly 70 ms of CPU a request across the cluster, though how much of that is background work wasn't measured. Swap was written in short bursts at 50 a second and hardly read. That run was quicker than the two before it, 5 seconds at the p95 at 30 a second against 7 and 8, with IntelliJ idle this time, so a laptop's runs still differ by more than a small change would (#57).

A profile of one node, 25 seconds with JFR in a ramp's step of 30 shoppers a second, was flat, with nothing taking more than about 7%. Decoding stored state took about 6.5%, mostly products read for carts. `EventLogger` took about 5%, saves sent between nodes, their HTTP on both ends, about 7%, and Kafka's consumers, seeking and fetching for each run, about 6 to 8%. Idle, the node hardly used the CPU, so its cost is the requests'. The node also stopped for garbage collection eight times in the 25 seconds, for 1.4 seconds in all, with young collections of a 350 MB heap taking 160 to 320 ms each. Collections that size usually take a few milliseconds, so its eight GC threads were probably waiting for CPUs too, with three nodes collecting on the same eight cores *(inferred)*. The profile had only 644 samples, so each share is give or take a point or two.

So `start-cluster.sh` now gives each node two parallel GC threads and one concurrent one. We also tried putting the containers on the host's network, so there were no proxies, and took it out again. Neither has shown a gain that holds. In the same ramp, profiled the same way, fewer GC threads first took the p95 at 30 shoppers a second from 4.8 seconds to 2.0, and a collection's median pause from 192 ms to 95. The host's network then gave 9.2 seconds, and straight afterwards the ports again, with the same GC threads as the 2.0 run, gave 8.0, with pauses of 152 ms. So the same settings differed fourfold in under half an hour, and the machine was full from 10 shoppers a second in both late runs, with Kafka using up to 1.4 cores where it had used 0.6. The CPU had been held back for heat for about 250 seconds in all since the laptop started, which may be some of it *(inferred: the counters weren't read during each run)*. Removing the proxies did free the 0.6 cores they took, but at that load nothing could show it, and since it only works on Linux it isn't worth keeping until a repeatable test shows it helps.

**Decisions.**

- *2026-11-13: try a run per partition.* It was slower: at 20 shoppers a second the p95 went from about 0.3 seconds to about 4. Runs of different partitions can't share their requests to Kafka, so each repository asked for end offsets and fetched up to twelve times where it had once, and Kafka reached a full core at 20 shoppers a second rather than 120.
- *2026-11-13: time a run first, and fix what it shows.* Writes waited for one another on Redis's one connection for writing, and applying an event read Redis one value at a time. Several connections for writing, and reading what a batch needs in one request, fixed both, and they're described in [Processes](docs/processes.md).
- *2026-11-13: keep runs taking turns, rather than overlapping them.* We built a run that writes its last batch while the next one reads, applying its own on top of it. Over two pairs of runs, it shortened the wait at 120 shoppers a second by about a fifth at best, and lengthened it at 80. That gain didn't justify what it added to `EventSourcedRepository`. Worth trying again on a machine that isn't short of CPU, once a load test can be repeated (#57).
- *2026-11-14: only a handler's reads catch up first.* Reads from requests had been waiting for runs too, and on a cluster asking other nodes to catch up, so they queued behind each other and held up the saves. With three nodes and about 40 shoppers arriving a second, the median request went from 23 seconds, with no shopper paying, to 2 seconds, with over 900 paying. [Processes](docs/processes.md) describes it. Saves are now what's slow: at that load adding an item took 7 seconds at the median, waiting for runs while holding their locks (#52).

**Direction.** Make a load test repeatable before trying more changes (#57): run each setting several times, alternating, record the CPU's throttling with each run, and ideally run the shoppers, or the shop, on another machine. Then measure the GC threads and the host network again, the host network with an override that only Linux uses, since a Mac has no host network to join. There's no one thing to fix in the node. Inside the node, decoding fewer products for carts, logging less in `EventLogger` and sending fewer saves between nodes would each save a few percent. `kill -5` says how long each step of a save takes, as [Shoppers](docs/shoppers.md#seeing-what-requests-wait-on) explains. Running the shoppers on another machine (#57) would give the shop back some of its CPU. In a profile of the server under load, decoding stored state took 12% of it, nearly all inventory items and products read for carts, logging every topic in `EventLogger` 4%, and `KafkaOwnership.owned()` 3%, mostly building maps on every call.

#### #52. A save holds its aggregate's lock while it waits for the projection

**Open** · Infrastructure

A save takes a lock from a set of 256, picked by the aggregate's key, and holds it while its event is written and read back. Under load the read-back waits for the projection (#51), so each lock is held for that long too. In the same test, 278 requests creating a cart were waiting for a lock at once, although every new cart has its own random ID. With a few hundred saves in flight, unrelated aggregates share a lock and wait for each other. In the ramps on 2026-11-14 (#51), at 40 shoppers a second, a cart's save waited 2 seconds for its lock at the median and 14 at the 95th percentile, longer than it then waited for the projection.

**Direction.** A faster projection shortens the wait without any change here, and more locks would make sharing rarer. Letting go of the lock before the read-back isn't simple, since the next save of the same aggregate has to see the event before it checks its version.

#### #57. A load test sends different requests each time it runs

**Open** · Load testing

The shoppers make their choices from a seed, but what they do next depends on the server's answers: a shopper whose checkout is refused, or whose card is declined, does something else. How many are refused changes from run to run, from 1,315 to 1,956 conflicts in four runs with one seed, so the runs send different requests. On 2026-11-13 four runs with one seed sent between 447 and 624 requests a second at 120 shoppers a second, and two runs of the same build differed by twice in their p95. That made a change of a fifth impossible to see. Running the shoppers on the same machine as the server makes it worse, since they compete for its CPU. See [Shoppers](docs/shoppers.md).

Until 2026-11-14 the shoppers all ran on one thread, so a busy run let them in late, and fewer arrived than it said: runs asked for 30 and 60 a second had 9 to 16. The rates in older results, such as #51's, are what was asked for, not what arrived.

**Direction.** Let the shoppers send a fixed script of requests that doesn't depend on the answers, made once from a seed, so every run sends the same ones at the same times. Running the shoppers on another machine would help as well.

#### #63. A cut-off run says the shop doesn't add up

**Open** · Load testing

When the shop falls behind, the shoppers still in it when the run's minute of grace ends are cut off, and a request that takes longer than 30 seconds counts as one with no answer. A shopper whose payment went through without them hearing back isn't counted as paid, though the sales count the order, so the report says the shop doesn't add up. On 2026-11-14 a run at 60 shoppers a second counted 902 orders paid and 1,018 in the sales, with 224 shoppers cut off and 112 requests timed out. Most likely nothing was lost, but the report can't tell that from a real mismatch *(inferred: the orders weren't matched one by one)*.

**Direction.** The report could count a shopper whose completing request got no answer as unknown, and check that the sales lie between the paid and the paid plus the unknown.

#### #64. A cluster that has just started is slow for a while

**Open** · Cluster

Right after `./start-cluster.sh`, requests take seconds, because the seed is still saving products while shoppers arrive, and every node's projections and caches are cold. In a run at 50 shoppers a second on 2026-11-14 started straight away, `GET /products` took 7 seconds at the median. Load tests wait 45 seconds after the cluster answers before starting, which hides it *(inferred: not timed separately)*.

**Direction.** Hold the balancer off a node until it has seeded, or let `GET /products` answer from the search before the seed is done. Measure first, with the save timings that `kill -5` writes.

### Bounded contexts

#### #33. Services still use other contexts' repositories

**Accepted** · Services

`SourceRulesTest` keeps each context's domain to what [the context map](docs/contexts.md) allows, but `CartService` and `CheckoutService` read the catalog and inventory directly.

**Direction.** Ports owned by sales, such as "what's available", with adapters in infrastructure, would close this, at the cost of a translation layer for every cross-context call.

### Frontend and API

#### #46. A facet lists only its 20 most common values

**Status:** Accepted. **Area:** search, frontend.

`CartService.findFacets` asks for at most 20 values of each attribute, those most products have first. The catalog's Color has more than that, so a shopper can't pick a rarer color, such as Lilac, until a search or another pick leaves fewer. It keeps the panel short and the count's cost bounded. A fix would be a "Show more" for an attribute, asking for its values alone with a higher limit.

#### #34. The UI doesn't react to other clients' changes

**Open** · Frontend

The cart and availability only refresh after the user's own actions or on page load, although the SSE stream carries what's needed. Notices pushed to shoppers are out of scope (#5). Whether reloading what's on the page, when an event about it arrives, counts as one is for the user to say.

### Build

#### #38. Gradle warns that the Kotlin Gradle plugin was loaded multiple times

**To confirm** · Build

It may be because `commerce-app` applies the Ktor plugin and `commerce-http` the Node plugin, so each subproject gets its own plugin classpath *(inferred)*. Nothing has broken from it so far.
