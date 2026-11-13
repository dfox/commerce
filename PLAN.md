# Plan

This file holds everything that isn't built yet: work in progress, what's planned or proposed, what's out of scope, and the known gaps in what exists. `README.md` and `docs/` describe only what the application does now, so when an item here is done, it leaves this file and its result goes into the docs.

## How to work from this file

This section is for agents as much as people. Read it, and the base prompt in `CLAUDE.md`, before starting on an item.

**Every item has a number**, such as #30, and a status. Numbers are never reused, so a reference to one stays unambiguous. The next free number is **#57**.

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

#### #51. A repository brings its copy up to date one run at a time

**In progress** · Infrastructure

On 2026-11-13 we ran `./shoppers.sh --ramp 10,20,40,80,120 --step 30s --pause 0` against one server on Kafka, Redis and OpenSearch. It kept up at 40 shoppers a second, about 300 requests a second, and fell behind somewhere between 40 and 80. Nothing failed, and the server used under a third of the machine's CPU, so requests were waiting rather than working. Coroutine dumps showed them waiting in `EventSourcedRepository.project()` more than anywhere else, and that group grew with the rate, from 12 coroutines to over 400 in the last step.

Before every read or save of an aggregate, its repository runs the projection, which asks Kafka for the end offsets, fetches what's new and writes it to Redis. A repository has one `projecting` mutex, so a run covers every partition the node owns, and runs take turns. A request that arrives during a run waits for it to end, and then for the next one. That's why `GET /cart/{id}`, which only reads, took 400 milliseconds at the median over the whole test. #31 is about what one run costs, and this item is about runs taking turns. Kafka stayed near a full core of CPU the whole time, which fits every run asking it for offsets and records *(inferred)*.

**Direction.** Let a run that starts while another is going pick up from where that one ends. Timing a run first (#55) would show which part of it costs most.

**Decisions.** *2026-11-13: try a run per partition.* We built it, with a kept Kafka reader for each partition, and it was slower: at 20 shoppers a second the p95 went from about 0.3 seconds to about 4. Runs of different partitions can't share their requests to Kafka, so each repository asked for end offsets and fetched up to twelve times where it had once, and Kafka reached a full core at 20 shoppers a second rather than 120. Reads that run only the partitions of the keys they ask for got about half of that back. *2026-11-13: go back to one run at a time, so the requests stay shared, and overlap runs instead: the next run starts from where the current one has read to while the current one is still writing, and each stream's waiters go as soon as its events are written.*

- [x] Time the parts of a run under load, to see what overlapping would save. Reading Kafka took 5 to 16 ms, writing to Redis 10 to 40 ms even for one or two events, and applying about 3 ms an event, mostly reading Redis. The writes were waiting for one another, on the one connection Redis had for writing. *2026-11-13: fix that first.* With eight connections for writing, a write no longer waits for another, and at 80 shoppers a second the p95 fell from 4.0 seconds to 1.8, and the slowest request from 16 seconds to 4. A write still took 5 to 10 ms under load, against 1 ms on a quiet server, which is the server being busy rather than Redis *(inferred)*.
- [x] Time the parts of a run again, now that writes don't wait for each other. With the ramp at 20, 40, 80 and 120 shoppers a second, it kept up to 80 (p95 1.9 seconds) and fell behind at 120 (p95 9.6 seconds). The machine's eight cores were busy the whole time, from the first step, with the server using about half and Kafka, OpenSearch, Redis and the shoppers the rest, so a load test on one machine is measuring the machine as much as the server. Carts were the slowest repository by far: applying took 2.5 to 3.6 ms an event, mostly the read of each cart's previous event to move it in `BY_LAST_CHANGE`, and at 120 a carts run held 174 events and took 800 ms, with waiters waiting 1.5 seconds. Stock was next, at about 3.5 ms an event. Every other repository's run stayed under 100 ms. A waiter waited about twice a run, for the one going and then its own. In a CPU profile of the server, decoding stored state took 12%, nearly all inventory items and products read for carts, logging every topic in `EventLogger` 4%, and `KafkaOwnership.owned()` 3%.
- [x] Decide what to do next. *2026-11-13: read what a batch's events need in one request first, since it shortens runs, and so the wait for them too, without adding work to a machine that's out of CPU.*
- [x] Read ahead in `StoreBatch`, with each repository naming what its events read. Applying a carts batch fell from 2.4 to 3.6 ms an event to 0.3 to 0.5, so 65 events took 22 ms where 174 had taken 630, and the other repositories fell from about 3 ms an event to 1 to 3, as they have fewer events to share the one request. A batch is now mostly its write, 30 to 70 ms under load.
- [x] Compare it with the build before, alternating runs with the same seed. Read ahead had the lower p95 at 120 shoppers a second in both pairs (4.9 and 3.3 seconds, against 5.6 and 10.7), but two runs of the same build differed by twice, so the load test on this machine can't say by how much. The machine was using a gigabyte of swap, and its eight cores were busy from the first step.
- [ ] Decide whether overlapping runs is still worth it, now that a run is mostly its write
- [ ] Overlap runs in `EventSourcedRepository`
- [ ] Update `docs/processes.md` and #31, #52 and #53 where they describe one run
- [ ] `./gradlew check`
- [ ] Run the load test again and compare with 40 to 80 shoppers a second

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

#### #31. Every save and every read reads its topic

**Accepted** · Infrastructure

A save waits until the projection has read its event back from the topic, and a read first brings the copy up to the topic's end, so that a context hearing of a change sees it in the copy it reads. On Kafka that's a seek, a request for the end offsets and a fetch on the reader kept for its partition, so a checkout's dozen saves take a few hundred milliseconds more than writing alone, and each read a few milliseconds. Every save also reads its partition's latest claim from Redis, so that a node that has lost its partition can't count its write as saved. With more than one node, a read of another node's partition asks that node to catch up first, which is a request to it, and a list asks every other node. Saves and reads of one stream waiting together share a run. A record the broker has confirmed can still show a moment later to a reader *(inferred)*, so a handler can now and then read a copy just short of what it heard of, and its event is tried again a moment later. See [Processes](docs/processes.md).

#### #32. Some reads still return everything

**Open** · Catalog, sales

A product's past versions and its history are rebuilt from its creation, so they grow with its edits, where a cart replays only what's after its snapshot. That's on the shopper's path as well as the admin's. Reading a cart finds each item's product as it was when it was added, with `findVersion`, for every item whose product has changed since, so a cart of 20 products that are edited often replays 20 histories each time it's read. The admin's history of a product loads every event at once, and isn't paged. See [How aggregates are stored](docs/domain.md#how-aggregates-are-stored).

**Direction.** Products would need snapshots of their own, every so many versions, if one were edited very often. Keeping each version under its own key would make `findVersion` one read, at the cost of a copy of the product for each edit.

#### #52. A save holds its aggregate's lock while it waits for the projection

**Open** · Infrastructure

A save takes a lock from a set of 256, picked by the aggregate's key, and holds it while its event is written and read back. Under load the read-back waits for the projection (#51), so each lock is held for that long too. In the same test, 278 requests creating a cart were waiting for a lock at once, although every new cart has its own random ID. With a few hundred saves in flight, unrelated aggregates share a lock and wait for each other.

**Direction.** A faster projection shortens the wait without any change here, and more locks would make sharing rarer. Letting go of the lock before the read-back isn't simple, since the next save of the same aggregate has to see the event before it checks its version.

#### #55. A load test can't see how long each step of a save takes

**Open** · Infrastructure

The shoppers' report says which route is slow, and a coroutine dump says where requests wait (see [Shoppers](docs/shoppers.md)). Neither says how long each step takes. A dump counts coroutines at one moment, so it showed that most slow requests were waiting for the projection (#51), but not whether a run spends its time on Kafka's offsets, the fetch or the write to Redis.

**Direction.** Time the lock, the write to the topic, each part of the projection and a request forwarded to another node, and report them as percentiles. Putting an event on the operations topic for every save would add to the load it measures, so it's probably counters that the admin page or the shoppers' report reads.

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

