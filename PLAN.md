# Plan

This file holds everything that isn't built yet: work in progress, what's planned or proposed, what's out of scope, and the known gaps in what exists. `README.md` and `docs/` describe only what the application does now, so when an item here is done, it leaves this file and its result goes into the docs.

## How to work from this file

This section is for agents as much as people. Read it, and the base prompt in `CLAUDE.md`, before starting on an item.

**Every item has a number**, such as #30, and a status. Numbers are never reused, so a reference to one stays unambiguous. The next free number is **#76**.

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

### #74. Everything on Kafka Streams

**In progress** · Infrastructure, cluster, storage

Today the application does by hand what Kafka Streams does for a living: each repository projects its topic into Redis and records how far it got, nodes share the partitions out through an ownership group, a node that lost a partition is fenced off by claims and epochs (`StoreClaims`, `StreamEpoch`, claim markers), saves are sent to the owning node, and translators publish at least once, so readers pass over repeats. The sales report on Streams (see [Events](docs/events.md#the-same-report-on-kafka-streams)) showed that Streams can take the counting over cleanly, but that it doesn't help with what Streams doesn't write itself: our appends, and our fencing on them.

That's the question everything else follows from. Streams' exactly-once covers what a topology writes, in one transaction with its state and its place in its input. A save today appends its event from the request, outside any topology, so if saves stay as they are, the claims, epochs and claim markers stay too, and moving the rest only moves the projections. Fencing comes for free only if saves go through Streams as commands.

**Checklist.**

- [x] The command mechanism, with attributes end to end: a save sends the event it proposes as a command, a processor checks it against the aggregate in its store and writes the event and its reply together, and the attributes are kept as a global table for reads
- [x] Products, with SKUs checked by the task that owns their partition
- [x] Carts
- [x] Checkouts and orders, whose processors write their integration events to `sales` in the same transaction, so a node runs no translators
- [x] Stock and reservations, whose processes span products
- [x] Sweeps for what's due, as global tables, which each aggregate's spec keeps as its due list. Choosing the node that runs each sweep goes with the ownership, in the removal step.
- [x] The fake payment processor, refunds and dead letters
- [ ] Remove Redis and the hand-built machinery, in steps that each leave the shop working:
  - [x] Service tests save through the topology, run in-process by Kafka Streams' `TopologyTestDriver`, with what it writes passed on to the test's own topics
  - [x] The repositories on the store, the projection and `FakePaymentProcessor` on the store go, and `Dependencies` takes the Streams ones. `StoreBatch` and `StoreCodecs` stay for the store's sales report and the stream owners, until they go.
  - [x] The translators go, and the sales report drops its pass over repeated sales and becomes the only report. Tests read it run in-process, as `TestLogs.salesReport` does.
  - [x] Claims, epochs, claim markers, `KafkaOwnership`, `StreamOwners` and forwarding requests to an owner go, in steps:
    - [x] One node sweeps and seeds: whichever a consumer group on a topic of one partition is assigned to
    - [x] Forwarding requests to an owner, the requests between nodes, `StreamOwners` and `COMMERCE_ADDRESS` go
    - [x] Subscriptions, the logger and the search become plain consumer groups, and `KafkaOwnership`, claims, epochs, claim markers and `AggregateLog` go
    - [x] `ClusterTest` goes or is rewritten, since its nodes already share one set of aggregates
  - [ ] `commerce-store`, `commerce-redis`, `REDIS_URL` and Redis in `start.sh` go
- [ ] Rewrite the docs, and `./gradlew check`

**Direction**, with commands through Streams:

1. A command topic for each aggregate, keyed as its events are. A processor for each runs a command against the aggregate in its state store, with the aggregate's own command method, and commits the event, the new state and its reply together. The domain doesn't change. A repository's `save` becomes sending a command and waiting for its reply, so the services barely change, but every save waits for a round trip through Kafka.
2. Aggregates kept together by their IDs, as `idWith` already does for a SKU's products, a holder's reservations and a cart's checkouts, are in the same partition, so the same task checks uniqueness across them, with no second set of locks.
3. Reads: an aggregate's state is in the stores of the node whose task owns its partition. A read for another partition goes to that node, using Streams' metadata, `queryMetadataForKey`, in place of `StreamOwners`, and the HTTP between nodes that saves use now. Lists that span partitions, such as orders newest first and the sweeps for what's due, either ask every node and merge, or are kept as global tables on every node, as the sales report is.
4. Translators become topologies that read a domain topic and write an integration topic in the same transaction, so nothing is published twice, and readers read only committed records.
5. Handlers with side effects, such as reserving stock or asking the payment processor for a refund, can't be retried inside a topology, which has no backoff or dead letters for them. Each stays a consumer, or becomes a processor that sends commands and leaves calling the payment processor to a consumer.
6. What goes: Redis, the `Store` port, `EventSourcedRepository`'s projection and `StoreBatch`, `StripedLocks` and `saving`, `KafkaOwnership`, `StreamOwners`, claims, epochs and claim markers, and most of [Running as a cluster](docs/cluster.md) and [Processes](docs/processes.md), which would be rewritten. The `EventLog` port can't stay broker-neutral, since topologies are Kafka's own (#66).

**Steps**, each leaving the shop working:

1. Translators, as in 4, which also lets the sales report drop its pass over repeated sales.
2. One aggregate end to end, attributes, since nothing else depends on them: commands, a processor, its store, reads routed to the owner, and its list.
3. Products, with SKUs, then carts, orders and checkouts, then stock and reservations, whose processes span products.
4. Lists and sweeps across partitions.
5. Remove Redis and the hand-built machinery, and rewrite the docs.

**Costs.** Every save waits for a round trip through Kafka, where it waits for one write to the topic now. Each node keeps its tasks' state on disk, and a node that takes a task over rebuilds that state from its changelog before it answers. A read of another partition's aggregate goes over HTTP to its owner, where any node reads Redis now. Tests that save anything need a broker and Streams' startup, which is about 5 seconds a topology. And it changes what the project teaches: the projection, positions and fencing that the docs walk through become Streams' own business, out of sight.

**Decisions.** *2026-11-16:* move everything to Kafka Streams, rather than only the sales report, the translators or the read models. *2026-11-16:* build it on Redis, rather than on the Postgres store, which was reverted, since Streams' stores replace the store either way. *2026-11-16:* saves go through Streams as commands, so Streams fences them and our claims, epochs and claim markers can go. *2026-11-16:* lists that span partitions are kept as global tables on every node, as the sales report is, rather than asking every node. *2026-11-16:* handlers with side effects stay as consumers on the log, with their retries and dead letters, and send commands to the aggregates they change. *2026-11-16:* the sales report on Streams, first tried on the Postgres line, is the starting point for the sales, with its setting kept until the stored report goes. *2026-11-16:* no translator topologies: once checkouts and orders take commands, their processors write integration events in the same transaction as the domain event, so a separate translator would be built twice. *2026-11-16:* the sales report drops its pass over repeated sales and becomes the only report in the removal step, rather than with checkouts and orders, since until then the old repositories and their translators, which publish at least once, are still what the tests and the default `Dependencies` use. *2026-11-16:* the fake payment processor's rules move to a module of their own, `commerce-fakepayments`, which the processor on the store and the one on Kafka Streams both follow, rather than being written again in `commerce-kafka`. *2026-11-16:* service tests run the real topology in-process with `TopologyTestDriver`, rather than one Streams for the whole run, whose shared topics would have every test's subscriptions handle the others' events, or a Streams for each test, which takes about 7 seconds to start and close alone and far longer when many start at once. Transactions and rebalances are tested by the Streams repository tests and the whole-node tests. *2026-11-16:* once ownership goes, the node that sweeps and seeds is whichever a consumer group on a topic of one partition is assigned to, rather than every node sweeping and seeding, which would do the work on every node and need seeding stock to be made safe to repeat.

## Planned and proposed

### #76. `bench.sh` still collects save timings

**Open** · Tooling, docs

Saves went through `AggregateLog` and timed each step in `SaveTimings`, which a server wrote on `kill -5` for `bench.sh` to collect. Saves go through Kafka Streams now, so there are no timings: `bench.sh` still sends `kill -5` and keeps what comes back, which is nothing unless `COMMERCE_DEBUG_PROBES` is set, and [Shoppers](docs/shoppers.md#seeing-what-requests-wait-on) still describes the timings table. Both need the timings taken out, and the time a save takes measured another way if it's still wanted, such as from Streams' own metrics.

Nothing planned or proposed.

## Out of scope

### #1. Real payment

**Out of scope** · Payments

`FakePaymentProcessor` decides each payment from a test card's token, and no money moves. It saves each call as the one webhook it sends, straight to the topic, so a webhook is delivered once, in order, as soon as it's saved. A real vendor keeps its own database and delivers webhooks over HTTP, at least once and sometimes out of order. A webhook only reaches the topic, never sales directly, so a real endpoint would put it there.

### #2. A database

**Out of scope** · Storage

Kafka is the store: every aggregate is saved as its events in its topic. Redis keeps the repositories' copy of the topics, with how far through each it has got, so a restart carries on from there. The product search is in OpenSearch, as a read model that's built again from the products topic, never as a record of truth.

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

#### #66. The log, the store and the search index each have one implementation behind a port

**Accepted** · Infrastructure

`EventLog`, `Store` and `SearchIndex` are ports with one implementation each, on Kafka, Redis and OpenSearch, in modules of their own. Another broker or store is unlikely, so the ports look like a layer of indirection that buys little. They're kept for what else they give:

- Test doubles wrap a real log or store by delegation to simulate what a real server won't do on demand: `FailingLog` and `LostAnswerStore` lose an answer, `LaggingLog` reads a moment behind, `UnreadableRecordLog` can't decode a record, and others fail a poll or count what's read. They test unsure aggregates, fencing, retries and dead letters.
- The repositories are written in the ports' terms, streams, opaque positions, claims, `acknowledge` and `retryLater`, and fenced `StoreBatch`es, while offsets, seeks, headers, commit metadata and Redis transactions stay in `commerce-kafka` and `commerce-redis`. That keeps them readable, which matters most in a teaching example.
- `commerce-infrastructure` sees only the ports, so the compiler keeps the broker out of the business code.
- They're small: `EventLog` has 10 functions, `Store` 7 and `SearchIndex` 6.

**Decisions.** *2026-11-13: keep the ports when the in-memory implementations were dropped (#58), so infrastructure still sees only them, and a test fake can wrap a real one.* *2026-11-15: keep them, rather than having the repositories use Kafka and Redis directly.* Moving the repositories down into the implementation modules instead would need a module depending on Kafka, Redis and OpenSearch at once, since a save writes to the log and then the store. That's today's `commerce-infrastructure` merged with them, with carts beside `KafkaConsumer.seek`. Merging each port's module with its implementation's, such as `commerce-store` with `commerce-redis`, would mean fewer modules, but `commerce-infrastructure` would then depend on Kafka and Redis at compile time.

#### #15. A store ahead of its topics isn't noticed

**Accepted** · Infrastructure

A restart reads only what came after the store's positions. A copy that gets ahead of its topics, such as Redis kept while Kafka's volume is deleted, isn't noticed: reset them together. An OpenSearch index kept that way still finds products from before, which the services leave out, so pages come back with gaps until `reset.sh` deletes it.

#### #53. `product-sales` falls behind under heavy load

**Accepted** · Reporting

`product-sales` counts one record at a time, under the lock that a rebuild takes to switch generations, and each record makes a read and a write to the store and a commit to Kafka. That's fine at a few shoppers a second, but each of those steps slows as the CPU fills. On 2026-11-15, at 80, 120 and 160 shoppers a second on three nodes, it counted about 50 records a second, falling to 20, and was about 9,000 behind when the shoppers stopped. It caught up at about 500 a second once they had. Only the admin's sales figures and revenue lag. Nothing else reads them.

The other subscriptions handle their partitions at the same time (see [Processes](docs/processes.md#choreographys-building-blocks)), which took `inventory-from-sales` from about 50 events a second to over 120 under the same load, and let it keep up at 80 shoppers a second. `product-sales` can't, since it keeps each product's total, which every partition's sales change.

**Direction.** Count a batch at a time: read what a batch of sales touches in one request, apply them all, and write and commit once. The check that skips a repeat straight after its first copy, and a rebuild's switch of generations, both work on one record at a time today, so they'd need to work on a batch.

**Decisions.** *2026-11-15: handle each partition's records at the same time in every subscription.* *2026-11-15: let `product-sales` lag under heavy load rather than count a batch at a time.*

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

#### #75. An aggregate moved to Kafka Streams starts without what the store had

**Open** · Infrastructure, Kafka

Once a kind of aggregate saves through Kafka Streams, its state is in Streams' stores, which start empty. Nothing reads its topic from before into them, so a shop that switches over without `./reset.sh` doesn't see the attributes, or later the products, it already had, and the seed saves them again under new IDs. A rebuild from the topic, as the sales report's generations do, would read the old events into the stores before the first command.

#### #71. A rebuilt Streams sales report leaves its old generation's topics

**Accepted** · Reporting, Kafka

A rebuild of `StreamsProductSalesReport` starts a new application ID, and once every node has moved to it, nothing deletes the old one's report topic, its stores' topics or its group. They're named with the prefix, so `reset.sh` deletes them, but a shop that rebuilds often keeps a copy of the sales for each rebuild. Deleting them needs every node to have moved first, which one node can't see.

**Direction.** The rebuilding node could delete a generation two behind the current one, since every node has long since moved past it, or each node could record the generation it reads, as `StreamOwners` records owners.

#### #72. The Subscriptions view doesn't show the Streams sales report

**Open** · Reporting, frontend

The sales are counted by Kafka Streams rather than a subscription, so the Subscriptions view has nothing for them, and a report that's fallen behind doesn't show. Streams knows each task's lag, through `KafkaStreams.metadataForLocalThreads` and its consumer group, so it could be shown beside the subscriptions as a row of its own.

### Schemas and events

#### #24. Schemas have no registry

**Accepted** · Avro

On Kafka, each record carries a fingerprint of the schema it was written with. A reader knows every version of each schema that `recordSchemas` has recorded, and `SchemaHistoryTest` refuses a change that the current schema couldn't read old records with. That only holds while every context is built from the same IDL. A record that can't be read is retried and then becomes a dead letter, and the event log in the UI leaves it out and reports `EventDecodeFailed`.

**Direction.** Separately deployed services would want a schema registry, such as Apicurio, to share schemas between them.

#### #25. A change in what an event means isn't caught

**Accepted** · Avro, domain

`SchemaHistoryTest` refuses a schema that can't read older records, and a record that can't be read becomes a dead letter that a later version can replay. But a field whose meaning changes while its shape stays the same reads without complaint, so nothing fails and there's nothing to replay. A change in meaning needs a new event, or a new version of it, that a mapping can turn the old one into, never a reused field.

#### #26. The event stream and the logs have no overall order

**Accepted** · Events

Each aggregate's events are in order, but topics and partitions interleave, such as a `StockReceived` before its `ProductCreated`. A client connecting to `/events` gets up to 60 recent events, 5 from each partition of six topics, in no order across them. Each event's `createdAt` shows when it happened.

#### #27. A report that the operations topic can't take goes to logback instead

**Accepted** · Events

Losing it mustn't fail a request, so `TopicServiceLog` catches the failure. This is where a broker's outage would show. The operations topic also keeps its records for only 7 days, so a logger that falls further behind than that skips the rest.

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

A save waits until the projection has read its event back from the topic, and a handler's read first brings the copy up to the topic's end, so that a context hearing of a change sees it in the copy it reads. Other reads take the copy as it is. On Kafka that's a seek, a request for the end offsets and a fetch on the reader kept for its partition, On one server at 8 shoppers a second on 2026-11-15, after the changes in #51, a save waited about 2.5ms for the projection at the median and 4ms at the p95, so a checkout's dozen saves take a few tens of milliseconds more than writing alone, and each handler's read a millisecond or two. Every save also reads its partition's latest claim from Redis, so that a node that has lost its partition can't count its write as saved. With more than one node, a handler's read of another node's partition asks that node to catch up first, which is a request to it, and a list asks every other node. Saves and reads of one stream waiting together share a run. A record the broker has confirmed can still show a moment later to a reader *(inferred)*, so a handler can now and then read a copy just short of what it heard of, and its event is tried again a moment later. See [Processes](docs/processes.md).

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

On 2026-11-15, after the changes in the decisions below, a ramp of 80, 120 and 160 shoppers a second on three nodes had no errors and added up, with a p95 of 0.4, 0.6 and 1.1 seconds. The laptop's ten cores were about 90% busy from the first step. The three nodes took about 3.2 cores, Kafka 1.15, OpenSearch 0.55, nginx 0.25 and Redis 0.2, all inside Docker's VM, which itself cost little beyond them. Docker Desktop's networking between the Mac and the containers, `com.docker.backend`, took about 1.45 cores, the shoppers 0.8 and the rest of the Mac 0.8. Every step of a save slowed together, five to ten times, as the CPU filled. A JFR profile of one node at 80 shoppers a second had no hot spot either. Kafka's client took about 37% of the node: the producer's sending thread 15%, the projection's reads 10%, consumers polling 9% and committing 3%, with Kafka's own metrics about 5.6% inside those. Serving HTTP took about 25%, requests between nodes 12%, Redis's IO 10%, `EventLogger` 4%, and encoding and decoding 3 to 4%. The application's own logic was a few percent. Garbage collection paused for 3 to 9ms at a time, about 0.2% of the run. The subscriptions that make several saves for each event fell behind first (#53).

**Decisions.**

- *2026-11-13: try a run per partition.* It was slower: at 20 shoppers a second the p95 went from about 0.3 seconds to about 4. Runs of different partitions can't share their requests to Kafka, so each repository asked for end offsets and fetched up to twelve times where it had once, and Kafka reached a full core at 20 shoppers a second rather than 120.
- *2026-11-13: time a run first, and fix what it shows.* Writes waited for one another on Redis's one connection for writing, and applying an event read Redis one value at a time. Several connections for writing, and reading what a batch needs in one request, fixed both, and they're described in [Processes](docs/processes.md).
- *2026-11-13: keep runs taking turns, rather than overlapping them.* We built a run that writes its last batch while the next one reads, applying its own on top of it. Over two pairs of runs, it shortened the wait at 120 shoppers a second by about a fifth at best, and lengthened it at 80. That gain didn't justify what it added to `EventSourcedRepository`. Worth trying again on a machine that isn't short of CPU, once a load test can be repeated (#57).
- *2026-11-14: only a handler's reads catch up first.* Reads from requests had been waiting for runs too, and on a cluster asking other nodes to catch up, so they queued behind each other and held up the saves. With three nodes and about 40 shoppers arriving a second, the median request went from 23 seconds, with no shopper paying, to 2 seconds, with over 900 paying. [Processes](docs/processes.md) describes it. Saves are now what's slow: at that load adding an item took 7 seconds at the median, waiting for runs while holding their locks (#52).
- *2026-11-15: let the producer wait 1ms to batch, and readers' fetches return at once.* Kafka's producer waited up to 5ms before sending each save's record, and a run's reader waited behind a fetch the broker held for 10ms. On one server at 8 shoppers a second, the two together took completing a checkout from about 95ms to about 49ms at the median. Under heavy load on three nodes, a run took a fifth less time, but requests were the same within the noise. Waiting 0ms to batch was tried too, and made the subscriptions fall a quarter further behind under load. [Running as a cluster](docs/cluster.md#running-three-servers) has the figures.
- *2026-11-15: send a Redis write's commands together.* A fenced write waited for Redis four times, and under load each wait was a wait for a thread too. Waiting twice halved a batch's write and took a fifth to a third off requests under heavy load on three nodes, and the subscriptions stayed further ahead. [Processes](docs/processes.md#how-a-repository-keeps-its-copy) has the figures. It's the first change to a run that has helped under heavy load, so the CPU the nodes wait for is worth looking at again before a different machine (#57).
- *2026-11-15: take about 80 shoppers a second as this laptop's limit with the current design.* Its CPU is full of plumbing rather than any one cost, so each cut left, such as forwarding keyed writes to their owner, which has since been built, or logging less, would save a few percent. #53 comes first, since the subscriptions falling behind is what a shopper and an admin would notice.

**Direction.** `./bench.sh` now makes a load test repeat, and on 2026-11-15 it found that two GC threads and eight give the same times under heavy load (see [Comparing settings](docs/shoppers.md#comparing-settings)). Measure the host network again with it, with an override that only Linux uses, since a Mac has no host network to join. There's no one thing to fix in the node. Inside the node, decoding fewer products for carts, and logging less in `EventLogger` would each save a few percent. Forwarding a write to its key's owner took saves sent between nodes from about 70,700 to about 27,700 in a heavy run, and 5 to 7% off request times ([Running as a cluster](docs/cluster.md#writes-go-to-their-owner-too)). `kill -5` says how long each step of a save takes, as [Shoppers](docs/shoppers.md#seeing-what-requests-wait-on) explains. Running the shoppers on another machine (#57) would give the shop back some of its CPU. In a profile of the server under load, decoding stored state took 12% of it, nearly all inventory items and products read for carts, logging every topic in `EventLogger` 4%. `KafkaOwnership.owned()` took 3% too, copying a map on every call, until 2026-11-15, when it began keeping one that's replaced only when ownership changes.

#### #52. A save holds its aggregate's lock while it waits for the projection

**Accepted** · Infrastructure

A save takes a lock from a set of 256, picked by the aggregate's key, and holds it while its event is written and read back. Under load the read-back waits for the projection (#51), so each lock is held for that long too. In the same test, 278 requests creating a cart were waiting for a lock at once, although every new cart has its own random ID. With a few hundred saves in flight, unrelated aggregates share a lock and wait for each other. In the ramps on 2026-11-14 (#51), at 40 shoppers a second, a cart's save waited 2 seconds for its lock at the median and 14 at the 95th percentile, longer than it then waited for the projection.

The projection is much faster now (#51), and the waits have gone with it. On 2026-11-15, at 80, 120 and 160 shoppers a second on three nodes, a save of a cart, a product's stock or a reservation waited no time for its lock at the median or the p95. Only checkouts waited, about 10ms at the p95 and 28ms at the p99, which is two requests for the same checkout, such as a double click, taking turns as they should.

**Direction.** More locks would make sharing rarer, if it shows up again. Letting go of the lock before the read-back isn't simple, since the next save of the same aggregate has to see the event before it checks its version.

#### #57. A load test still shares one laptop

**Open** · Load testing

`./bench.sh` makes runs repeat, as [Comparing settings](docs/shoppers.md#comparing-settings) explains: every run starts afresh and warms up, and the settings take turns over rounds. On 2026-11-15, four heavy runs of two settings were within about 3% of each other, where two runs of one build had differed by twice. That's on a laptop with nothing else busy, though. The shoppers, the three nodes, Kafka, Redis and OpenSearch still share its ten cores, which are about 87% busy at `--profile heavy`, so a heavier load or something else running would bring the noise back *(inferred)*. And the script only sees whether macOS recorded a thermal warning, not how long the CPU was held back for heat, which needs `sudo powermetrics`.

**Direction.** Run the shoppers, or the shop, on another machine, which would also show how much of the laptop's CPU they take. Run more rounds where a difference is small.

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
