# Plan

This file holds everything that isn't built yet: work in progress, what's planned or proposed, what's out of scope, and the known gaps in what exists. `README.md` and `docs/` describe only what the application does now, so when an item here is done, it leaves this file and its result goes into the docs.

## How to work from this file

This section is for agents as much as people. Read it, and the base prompt in `CLAUDE.md`, before starting on an item.

**Every item has a number**, such as #30, and a status. Numbers are never reused, so a reference to one stays unambiguous. The next free number is **#163**.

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

### The code reviews' bugs

**In progress** · Several areas

The code reviews of 2026-12-10 found the bugs below, which are being fixed in this order: security first, then what a shopper sees, then what stalls work in the background, then the rest. Each item's own entry says what happens and how to fix it. Tick an item off here, and delete its entry, once it's fixed.

#128, #130 and #134 wait on whether #119 replaces the index of records, which would remove them.

- [x] #137 Signing in could send the browser to another site
- [x] #120 Asking for a cart as its shopper leaves answers 500
- [x] #122 A shopper's leaving that throws stops the expiry sweep
- [x] #123 A finished checkout whose cart was merged away can't be finished again
- [x] #129 A record that can't be written stops its log being indexed
- [x] #121 A shopper who left leaves a cart behind each time they ask for one, with #142

  *2026-12-10: the shopper is given the cart before it's saved, so a removed shopper is refused before any cart exists, and `ShopperRemoved` from `createCart` isn't reported. POST /cart keeps its second call, as the one exception to one service call per route, since only a route can start a session.*

- [x] #140 A sign-in attempt's cookie doesn't say when it runs out
- [x] #138 Another site can sign an admin out
- [x] #139 A sign-in while the realm's keys can't be fetched says it expired
- [x] #131 Records written in the same millisecond can come back out of order
- [x] #133 The build clears each batch after handing it to the index
- [x] #132 A record's time is the command's, not when the log took it
- [x] #141 A cart event's SSE ID doesn't name its stream
- [x] #146 A save whose reply is late ends the subscription that made it
- [x] #149 If the replies loop fails once, every save on the node times out
- [ ] #145 A sales rebuild on a real broker never finishes
- [ ] #147 A rebuild that fails leaves its new generation running
- [ ] #148 One error stops a node following newer sales report generations
- [ ] #154 The entity log asks for a version again and again while it fails
- [ ] #155 Removing a cart item drops keyboard focus to the top of the page
- [ ] #156 A slow reload can show an older read over a newer one
- [ ] #157 A page turned while an action runs is turned back when it finishes
- [ ] #158 One failed refresh stops the orders table following a return
- [ ] #159 The records list can mix up two records written at once
- [ ] #150 Consumer backlogs are wrong for a group that reads several topics
- [ ] #151 Closing a log while something reads it can throw
- [ ] #160 A photo picked while an action runs is ignored, and can't be picked again
- [ ] #161 The product form fills itself from the update's answer
- [ ] #128, #130 and #134, once #119 is decided

## Planned and proposed

### #116. Tests in a real browser

**Proposed** · Build

Nothing runs the shop in a browser. The frontend's tests run in Node, on logic that needs no DOM, and the integrated suite drives the API through Ktor's test host. So what only a browser does goes untested: the pages themselves, the cookies a browser keeps or refuses, `SameSite` and redirects, the admin page sending itself to sign in on a 401, and the shop's "Sign in" and "Sign out". `SignInOnKeycloakTest` already plays a browser by hand, finding Keycloak's form with a regex and carrying its cookies itself, which breaks if Keycloak's page changes and doesn't show what a real browser would do.

Playwright could drive a real browser through a few whole journeys: buying something, signing in with a cart, and an admin editing a product. They'd sit beside the integrated suite's green paths, not replace the route and service tests, since a browser test is slow and has more ways to fail for reasons that aren't the code's. Playwright has a Java API, so the journeys could run in the integrated suite against a node listening on a real port, as `MetricsTest` starts one, rather than as a second test runner in Node. Either way, CI would download a browser, and the frontend's rule against adding a test library would need revisiting. Keycloak only sends browsers back to `http://localhost:8080`, so the node would need that port, or the test's realm another redirect.

### #119. Investigations that read the topics when asked

**Proposed** · Back office, operations

The back office finds records by correlation ID or actor in a copy of every topic that [IndexedRecords](commerce-infrastructure/src/main/kotlin/io/dfox/commerce/infrastructure/backoffice/IndexedRecords.kt) keeps in OpenSearch. That copy is made all the time, for something that's used now and then: support looking into what happened to a shopper who wrote in, or a bug someone reported, and forensics after the fact. Neither needs an answer within milliseconds, and keeping the copy costs every request (#118), as well as the code that builds it again when OpenSearch loses it.

The topics already hold everything, and the event topics keep it forever. Each record carries its correlation ID and actor in its headers, so a scan can skip a record without reading its body, and Kafka can find where a time starts in each partition, so a window such as "last Tuesday afternoon" reads only that part. Reading the log again to answer a question is also what event sourcing is meant to make possible, which suits the teaching.

So an admin would ask for an investigation: an actor or a correlation ID, and optionally a time window. The request is published as `InvestigationRequested`, with who asked, which is itself a record worth having for forensics. One node takes it, through a consumer group as the sweeps do, scans the topics, writes the records it found as a report to SeaweedFS, since a report can be too large for a topic, and publishes `InvestigationCompleted` with the report's ID, or `InvestigationFailed`. The back office lists investigations with their state and opens a finished report. Reports would expire after a while, so they don't become a lasting copy of the topics.

What it gives up:

- **Each step waits.** Support moves from a shopper's requests to one of them and back, and every new question is a new scan. A report for an actor could show everything under the correlation IDs it found, which answers most of what comes next.
- **The operations topic keeps 7 days.** The index keeps errors beyond that, since it never removes anything, but a scan only finds what the topic still holds.
- **A scan competes with the shop** while it runs. Running one at a time, or reading at a capped rate, keeps that small.

A smaller index of only correlation IDs, actors, times and places would answer faster, but would bring back a cost on every record and the code for building it again.

If it's built, `IndexedRecords`, the OpenSearch record index and its build would go, and so would #118.

**To decide.** How long the operations topic keeps its records, now that it would be the only copy. Whether the records page goes now or once investigations replace it.

**Decisions.** *2026-12-03: proposed by the user, to replace keeping a searchable copy of every record.*

## Out of scope

### #1. Real payment

**Out of scope** · Payments

`FakePaymentProcessor` decides each payment from a test card's token, and no money moves. It saves each call as the one webhook it sends, straight to the topic, so a webhook is delivered once, in order, as soon as it's saved. A real vendor keeps its own database and delivers webhooks over HTTP, at least once and sometimes out of order. A webhook only reaches the topic, never sales directly, so a real endpoint would put it there.

### #2. A database

**Out of scope** · Storage

Kafka is the store: every aggregate is saved as its events in its topic, and Kafka Streams keeps each one's current state in its stores, which Kafka backs up, with a copy on every node. The product search is in OpenSearch, as a read model that's built again from the products topic, never as a record of truth.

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

### Carts and shoppers

#### #117. A shopper whose leaving fails stays for good

**Open** · Sales

When the sweep expires a cart, its anonymous shopper leaves in a second save, as [Shoppers leave](docs/design/domain.md#shoppers-leave) explains, and so does an anonymous shopper whose cart moved when they signed in. If that save fails, it's reported and left, and if the node stops between the two saves, it isn't even reported. Either way the cart is gone, so nothing will ever try again, and that shopper stays in every node's copy for good. It's one shopper per failure, so it only matters if failures are common.

A direction: the sweep could also read shoppers whose cart is gone, which needs shoppers listed by when they last changed, as carts are. Or the cart's expiry could be published, with its owner, for a subscription to have the shopper leave, which retries until it's done.

### Seeding

#### #92. A product drawn again keeps its earlier generated image

**To confirm** · Seed

Seeding removes a product's placeholder once its generated image is added, since the placeholder's ID comes from the SKU alone. An earlier generated image's ID comes from bytes that are gone once the image is drawn again, so the seed can't tell it from a photo an admin added, and the product keeps both. Removing it would need the seed to remember which photos it added, such as in a note on the product or a file beside the images. See [Domain](docs/design/domain.md).

### Catalog

#### #99. A family that stopped being made is left empty

**Accepted** · Catalog

Making a family from a product saves the family, then lists the product, then joins it. If it stops after the first, the family has no products, and trying again makes another. Two admins making variants of one product at the same moment can leave one too, listing a product that's in the other family. Nothing shows either of them, except an entity's log. See [Product families](docs/design/domain.md#product-families).

#### #100. A product can't leave its family

**To confirm** · Catalog

A product that joined a family stays in it, and a family only stops listing one that joined another. So a product added to the wrong family can't be taken out. Leaving would need an event on the product, and a process that saves both, as joining has, and a product that joined again would need its document's version in the search never to go down.

#### #101. A variant's form shows its problems only at the top of the page

**Open** · Frontend

The forms in `FamilyControls` show what the server refused in the page's error band, but don't mark the field, as a product's own form does. And `VARIANT_VALUES_MISSING`, when an attribute is added to a family, doesn't say which of its products has no value for it.

### Payment and checkout

#### #7. A payment the processor can't explain holds the checkout

**Accepted** · Payments

When paying fails, checkout asks the processor whether money was taken and voids any hold left on the card. If the money was taken after all, its capture's webhook finishes the sale at once. But if the processor can't answer, the checkout stays completing until recovery settles it, 5 minutes later as in #8, so the shopper can't try again until then. That's the price of never forgetting a hold. A processor that stays down longer keeps the hold until it's back. See [Checkout](docs/design/checkout.md).

#### #8. A checkout that stops before its money is taken takes 5 minutes to recover

**Accepted** · Sales

A request that stops after the money is taken is finished from the capture's webhook, as soon as the `sales-from-payment-webhooks` subscription reads it. But one that stops before capturing leaves no webhook to say so, so `recoverCompletions` voids any hold on the card and reopens the checkout only once it began paying 5 minutes ago, and until then its cart and stock are held. A request that really is still paying after 5 minutes would be treated as stopped *(inferred: nothing here is that slow, but a real processor's slowest call would set the wait)*.

#### #9. Two starts at once can briefly answer `CHECKOUT_IN_PROGRESS`

**To confirm** · Sales

The loser of a race to reserve finds the winner's checkout once it's recorded, but in the moment between the winner reserving and recording it there's nothing to return, so the loser asks the client to try again rather than waiting.

#### #43. An expired cart stays in its topic

**Accepted** · Sales

A cart left for 30 days expires, and it's removed from every node's copy. But the carts topic keeps its events, since Kafka can't drop one key's records, so the topic grows with every cart ever made. The task that saves carts also keeps that each expired cart's ID was used, so it can't be used again, which is one small value per expired cart. See [How carts expire](docs/design/domain.md#how-carts-expire).

**Direction.** If the topic's size mattered, carts could be written to a compacted topic as their whole state, rather than as events, at the cost of carts no longer being event sourced.

### Inventory

#### #11. Holding stock across products isn't atomic

**Accepted** · Inventory

A reservation holds product by product, so another shopper can see stock held for a moment by a reservation that's about to find a shortage and give it back. A reservation that stops part way gives its stock back when its holds run out, and the sweep records it. See [Concurrency](docs/design/concurrency.md).

#### #12. A release that stops part way leaves holds behind

**Accepted** · Inventory

The sweep only reads reservations that are holding or held, so one recorded as released with some holds left keeps them until it's released again. They stop counting once they run out, so no stock is lost, but they stay among the product's holds. A pin or unpin that stops part way happens while a checkout is being paid for, so the recovery in #8 finishes it.

### Returns

#### #13. A refused refund needs a person

**Accepted** · Returns

`ReturnRefundFailed` ends a return with its items back in stock and no money returned. Nothing alerts anyone beyond the order's status and the logged event. See [Returns](docs/design/returns.md).

#### #14. Returned items go straight back on sale

**Accepted** · Returns, inventory

There's no inspection step.

### Messaging and choreography

#### #145. A sales rebuild on a real broker never finishes

**Open** · Reporting, Kafka

`StreamsProductSalesReport.rebuild` waits until the new generation's report has reached each partition's end offset less one. But sales' records are written by the aggregates' topology inside a transaction, so the last offset in each partition is the transaction's commit marker, not a record, and the newest record the report can reach is two before the end. So a rebuild waits out its 5 minutes and throws, unless a new sale happens to arrive in every partition meanwhile. The tests don't catch it, since they publish sales without a transaction.

**Direction.** Count a partition as caught up when nothing committed is left after the report's place, such as by asking a `read_committed` consumer where its end is, and test with sales written in a transaction.

#### #147. A rebuild that fails leaves its new generation running

**Open** · Reporting, Kafka

If `rebuild` throws after opening the next generation, as #145 makes it do, that generation's `KafkaStreams` is never closed, and keeps its threads, its metrics and the lock on its state directory. Trying again opens the same generation number, so a second `KafkaStreams` with the same application ID starts against the same directory and fails to lock it, or rebalances against its twin.

**Direction.** Close the generation when the rebuild fails, and when `follow` fails to open one.

#### #148. One error stops a node following newer sales report generations

**Open** · Reporting, Kafka

`start` launches a loop that follows the generation topic, with no error handling. If `latestGeneration()` throws, such as on a broker blip, or opening the new generation times out, the loop ends, and the node keeps serving the old generation's totals after the other nodes have moved on.

**Direction.** Run each step with `keepRunning`, as the subscriptions do, reporting what fails.

#### #150. Consumer backlogs are wrong for a group that reads several topics

**Open** · Kafka, telemetry

The `commerce.consumer.backlog` gauge is tagged with the group and the partition, but not the topic, and the logger and the record index each read every topic as one group. So the gauges for the same partition of different topics share an ID, Micrometer keeps only the first, and revoking one topic's partition removes the gauge for all of them. The dashboard can show no backlog while records pile up.

**Direction.** Tag the gauge with the log's name.

#### #151. Closing a log while something reads it can throw

**Open** · Kafka

`KafkaEventLog.close` says it closes the reader it keeps once nothing is reading, but it closes it at once, without taking the `reading` lock. A `readAll` still running on another thread, as during shutdown, is then using a consumer that's being closed, which Kafka refuses with `ConcurrentModificationException`, so `close` stops part way and leaves the other logs open.

**Direction.** Take the lock before closing the reader, or make the KDoc say what it does.

#### #66. The log and the search index each have one implementation behind a port

**Accepted** · Infrastructure

`EventLog` and `SearchIndex` are ports with one implementation each, on Kafka and OpenSearch, in modules of their own. Another broker is unlikely, so the ports look like a layer of indirection that buys little. They're kept for what else they give:

- Test doubles wrap a real log by delegation to simulate what a real server won't do on demand: `UnreadableRecordLog` can't decode a record, and others fail a poll. They test retries and dead letters.
- The subscriptions, in `commerce-messaging`, and the product search, in `commerce-infrastructure`, see only the ports, so the compiler keeps the broker out of the code that runs the services.
- They're small.

The repositories aren't written against a port. They're in `commerce-kafka`, since they save through Kafka Streams topologies, which are Kafka's own, so a broker without Streams would need repositories of its own.

**Decisions.** *2026-11-13: keep the ports when the in-memory implementations were dropped (#58), so infrastructure still sees only them, and a test fake can wrap a real one.* *2026-11-15: keep them, rather than having the repositories use Kafka directly.* *2026-11-16: move the repositories into `commerce-kafka`, saving through Kafka Streams, which the log's port can't describe.*

#### #98. A product and its family changing at once can leave an old document in the search

**Open** · Search

A product's document holds its family's name too, and its version is the product's and the family's added together. If both change at once, and the nodes handling the two events each have a copy that's behind on the other, they write two different documents with the same version, and the last one written stays. The product is then found or ordered by its old text, or its family's, until either changes again or the search is rebuilt. What's shown is always right, since it's loaded from the catalog. Fixing it would need the index to keep both versions and refuse a document that's behind on either, with the refused write tried again. See [Product search](docs/design/search.md#listing-a-family-once).

#### #15. A search index ahead of its topics isn't noticed

**Accepted** · Infrastructure

An OpenSearch index kept while Kafka's topics are deleted still finds products from before, which the services leave out, so pages come back with gaps until `reset.sh` deletes it. Reset them together.

#### #16. A dead letter waits for a person

**Accepted** · Messaging

An event that fails 10 times is set aside so the rest can go on, and recorded as a `DeadLetter` on the dead-letters topic, which the Subscriptions view lists. Nothing replays one on its own, since a record that failed ten times would most likely fail again, so it waits until someone replays or dismisses it, and nothing alerts anyone beyond the count. A consumer's attempts at a record are kept in memory, so they start again after a restart. See [Dead letters](docs/design/processes.md#dead-letters).

#### #17. A long outage makes dead letters

**Accepted** · Messaging

A failing event is retried with a delay that doubles up to 30 seconds, and becomes a dead letter after 10 attempts, about 80 seconds in. A refund waiting on a processor that's down for longer becomes one, and is replayed by hand once the processor is back, as in #16. A translation that can't reach the sales topic for as long becomes one too, so a paid checkout's stock isn't sold, or a return's refund asked for, until it's replayed.

#### #114. Nothing tests what happens when the broker misbehaves

**Open** · Messaging, tests

The tests run against a Kafka that always answers, so what the code does when it doesn't is never run. That includes a wait that runs out, such as a save waiting for its reply, a Streams instance that stops as it starts, a group taking partitions away as lost, and a follower starting again after a failure. Each is written to fail loudly or recover, but a mistake in one would only show in production, during an outage. [Coverage](docs/operating/build-and-test.md#coverage) explains what the tests leave out.

**Direction.** A proxy between the tests and the broker that can drop or delay its traffic, such as Toxiproxy in a container beside Kafka's, would let a test in `commerce-kafka` cut the broker off part way through and check what each does.

#### #18. Views lag behind the request that changed them

**Accepted** · Messaging, frontend

A return comes back `STARTED`, and a paid checkout's stock shows as held rather than sold for a moment. A product just created takes a moment to be listed, since both product lists come from the search, and a renamed one can be found by its old name until the search catches up. The admin's orders reload while a return is unfinished, but other views don't.

#### #20. A subscription's latest error is only on the node that hit it

**Accepted** · Messaging, cluster

Each node handles the partitions its groups give it, and a consumer's attempts at a record and its latest error are kept in that node's memory, so the Subscriptions view on one node shows only its own errors, though it shows every partition's progress. When a partition moves, the node that has it next carries on from what the group committed, so a record handled but not yet committed is handled again, which every handler allows for.

#### #23. A dead letter that can't be recorded is only in the logs

**Accepted** · Messaging

The log has already moved past the record when the subscription records it, so if the dead-letters topic can't take it, the subscription reports `DeadLetterRecordFailed` beside `EventDeadLettered`, and the record has to be found from those.

#### #75. A shop saved before Kafka Streams starts without its aggregates

**Open** · Infrastructure, Kafka

Every aggregate is saved through Kafka Streams, whose stores start empty the first time and are rebuilt from their changelogs after that. A shop whose topics hold events saved before Streams kept the aggregates has nothing in those stores, so it doesn't see what it had, and the seed saves it again under new IDs, and its topics also hold the claim markers that readers no longer pass over. Such a shop has to be reset with `./reset.sh`. A rebuild from the topics, as the sales report's generations do, would read the old events into the stores before the first command.

#### #71. A rebuilt Streams sales report leaves its old generation's topics

**Accepted** · Reporting, Kafka

A rebuild of `StreamsProductSalesReport` starts a new application ID, and once every node has moved to it, nothing deletes the old one's report topic, its stores' topics or its group. They're named with the prefix, so `reset.sh` deletes them, but a shop that rebuilds often keeps a copy of the sales for each rebuild. Deleting them needs every node to have moved first, which one node can't see.

**Direction.** The rebuilding node could delete a generation two behind the current one, since every node has long since moved past it, or each node could record the generation it reads, as `StreamOwners` records owners.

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

### Performance and cluster

#### #118. A consumer group commits every record on its own

**Open** · Performance, messaging

`KafkaEventLog`'s consumer commits the group's place with `commitSync` each time a record is acknowledged, which is a round trip to Kafka for every record. That's fine for a subscription, which reads only the topics it reacts to. But the logger and the [index of records](docs/design/processes.md#finding-what-a-request-did) read every topic, so between them they commit twice for every record the shop writes. In a heavy run of `./bench.sh` on 2026-12-03, the logger committed about 254,000 times and the indexer about 236,000, while all the subscriptions together committed fewer than 50,000.

The index of records made every request slower when it arrived in `d5ae267`. Benchmarking each step of the identity work found that sessions, sign-in, the actor on every record and removing anonymous shoppers cost little, and the index cost the rest. The indexer then wrote a bulk request to OpenSearch for whatever each poll returned, which under load was a few records. Making it wait a second after each batch recovered most of the cost, in two rounds each:

| Setting | All requests, p50 / p95 | Completing, p50 / p95 | Save p95 | Servers' CPU |
|---|---|---|---|---|
| Before the index (`d2328e6`, an earlier run) | 18 to 19 / 173 to 179 ms | 164 to 168 / 238 to 253 ms | 41 to 43 ms | 2.2 to 2.3 cores |
| The index writing every poll (`2cca51e`) | 31 to 33 / 271 to 301 ms | 253 to 281 / 402 to 426 ms | 62 to 67 ms | 2.7 to 2.8 |
| The index gathering for a second | 21 to 22 / 203 to 208 ms | 187 to 196 / 290 to 309 ms | 48 to 50 ms | 2.4 to 2.5 |

What's left is still slower than before the index, and the commits look like the likeliest cause, since saves, which wait on Kafka, are still slower too *(inferred: not measured on their own)*.

**Direction.** Let a consumer acknowledge a run of records at once, such as everything up to a record in its partition, and commit once for it. That's a change to `EventConsumer`, so `EventLogContract` would need a rule for it. The logger and the indexer would acknowledge each partition's list once it's handled. If [#119](#119-investigations-that-read-the-topics-when-asked) replaces the index, only the logger's commits are left.

#### #78. The sales report's lag leaves out what Streams has buffered

**Open** · Reporting, operations

The dashboard's and `bench.sh`'s `sales-lag` is Kafka Streams' own lag for the sales report, which counts only the records it hasn't fetched. Streams fetches ahead, and keeps up to a thousand records a partition until it processes them, so a report that's well behind can show a lag of none. The subscriptions had the same problem, which each consumer's own backlog gauge fixed, but Streams doesn't say how many records it holds.

**Direction.** The report already records, in its store, the offset of the last record it counted in each partition of sales' log, which a rebuild compares with the log's ends. A gauge could do the same, asking for the ends as it's read. Commit markers take offsets that are never counted, so it needs the same care with the last offset that `awaitCaughtUp` takes.


#### #30. Several servers can run, with some limits

**Accepted** · Cluster

Kafka Streams shares the aggregates' partitions out between the nodes, and each consumer group the subscriptions'. See [Running as a cluster](docs/operating/cluster.md). What's left open:

- **One node sweeps.** Expiry and recovery run on whichever node the sweeper group gives its one partition, which is enough while one node keeps up with them.
- **The sales report is counted by one task**, since the totals and the order of the best sellers span every sale.
- **The partition count is fixed at 12**, which is also the most nodes that can share the work, since keys would move if it changed.
- **A node that crashes holds saves up for about 10 seconds.** Its tasks and partitions move once its sessions with the broker run out, and saves to them wait until then. A node that stops cleanly hands them over at once.

#### #57. A load test still shares one laptop

**Open** · Load testing

`./bench.sh` makes runs repeat, as [Comparing settings](docs/operating/shoppers.md#comparing-settings) explains: every run starts afresh and warms up, and the settings take turns over rounds. On 2026-11-15, four heavy runs of two settings were within about 3% of each other, where two runs of one build had differed by twice. That's on a laptop with nothing else busy, though. The shoppers, the three nodes, Kafka and OpenSearch still share its ten cores, which are about 87% busy at `--profile heavy`, so a heavier load or something else running would bring the noise back *(inferred)*. And the script only sees whether macOS recorded a thermal warning, not how long the CPU was held back for heat, which needs `sudo powermetrics`.

**Direction.** Run the shoppers, or the shop, on another machine, which would also show how much of the laptop's CPU they take. Run more rounds where a difference is small.

#### #63. A cut-off run says the shop doesn't add up

**Open** · Load testing

When the shop falls behind, the shoppers still in it when the run's minute of grace ends are cut off, and a request that takes longer than 30 seconds counts as one with no answer. A shopper whose payment went through without them hearing back isn't counted as paid, though the sales count the order, so the report says the shop doesn't add up. On 2026-11-14 a run at 60 shoppers a second counted 902 orders paid and 1,018 in the sales, with 224 shoppers cut off and 112 requests timed out. Most likely nothing was lost, but the report can't tell that from a real mismatch *(inferred: the orders weren't matched one by one)*.

**Direction.** The report could count a shopper whose completing request got no answer as unknown, and check that the sales lie between the paid and the paid plus the unknown.

#### #64. A cluster that has just started is slow for a while

**Open** · Cluster

A cluster that has just started takes a while to be ready, and is slower for a while once it is. Measured on 2026-11-17, with `./start-cluster.sh --telemetry` after `./reset.sh`, and a heavy run of shoppers started the moment the seed had finished:

| From the start | What happened |
|---|---|
| 5 s | The balancer gets an answer from a node, but its sales report isn't running, so a request for the sales gets a 500 |
| 21 s | The sales answer |
| 89 s | The seed has finished |
| About 40 s after the shoppers start | Requests settle to the times of a cluster that has warmed up. Until then the p95 is two to three times as long |

The seed saves one product at a time, its product and then its stock, and each save waits for its round trip. During the seed a save took about 130 ms at the p95, against 37 ms once shoppers were busy, and the three nodes used about one core between them, so the seed spends its time waiting rather than working. The first ten seconds of load used five cores, where later ones used two or three, which looks like the JVM compiling the code that's busiest *(inferred)*. In the same run, 11 items added to carts got a 404, as if the node didn't yet have the product its search had found *(inferred: not looked into)*.

The shoppers plan their visits from the products there are as they start, so a run that starts before the seed has finished finds nothing. That's why load tests wait for the cluster.

A node now answers 503 until its Kafka Streams and sales report run, so nothing gets a 500 from a node that's half started, as [Running as a cluster](docs/operating/cluster.md#seeding) explains. What's left is the seed's minute and a half, and the slower minute after it.

**Direction.** Seed several products at once, which is safe since a product's first stock can't be received twice and each SKU is checked in its own partition. Warming a node up before it takes traffic would shorten the slow minute, at the cost of a start that takes longer.

**Decisions.** *2026-11-17: a node answers 503, with Retry-After, until its aggregates and sales report run, and the balancer tries a read on another node when it gets one. Seeding in parallel and warming up are left for now.*

### Back office records

These are gaps in the copy of every topic that [IndexedRecords](commerce-infrastructure/src/main/kotlin/io/dfox/commerce/infrastructure/backoffice/IndexedRecords.kt) keeps in OpenSearch. If #119 replaces that copy with investigations run when asked, #128, #130 and #134 go with it.

#### #128. The index of records can fall behind and not catch up

**Open** · Back office

Each log's loop waits `gatherFor`, a second, after every batch that wasn't empty, so that under light load each write to the index carries more than a few records. But it waits after a full batch too, so each log is written at no more than about 500 records a second. Say the `records` group starts on a new index, or after a reset, with millions of records to read: that takes hours. And traffic faster than that leaves the group further behind for as long as it lasts, so a search by correlation ID misses the latest records, although the KDoc says it's about a second behind.

**Direction.** Wait only when a batch wasn't full, since a full one means more is waiting.

#### #130. An index that OpenSearch loses isn't built again until the node restarts

**Open** · Back office

`buildIfNew` checks the index's mark once, when the node starts, and its KDoc says it builds the index again after OpenSearch lost it. But if OpenSearch loses it while the node runs, such as when it restarts without its storage, nothing checks again. The group writes only new records, so every older one stays missing until a node restarts. `OpenSearchRecordIndex` also remembers that it created the index, so the group's writes have OpenSearch make a new one with a mapping it guesses, where `id` is text rather than a keyword, so sorting on it may fail.

**Direction.** Check the mark from time to time, or when a write finds the index missing, and build it then. `OpenSearchRecordIndex` would need to forget that it created the index.

#### #134. Every node builds the index of records at once

**Open** · Back office, cluster

Each node checks the index's mark when it starts, so on a new index every node in the cluster reads every topic and writes all of it, and three nodes do the work three times. The writes are the same, so the index ends up right, and it only happens on a new index.

**Direction.** Have one node build it, as one node sweeps carts.

### Bounded contexts

#### #33. Services still use other contexts' repositories

**Accepted** · Services

`SourceRulesTest` keeps each context's domain to what [the context map](docs/design/contexts.md) allows, but `CartService` and `CheckoutService` read the catalog and inventory directly.

**Direction.** Ports owned by sales, such as "what's available", with adapters in infrastructure, would close this, at the cost of a translation layer for every cross-context call.

### Frontend and API

#### #106. A list that fails its first load stays failed until the page is reloaded

**Open** · Frontend

Once on 2026-11-30, the shop's products failed to load while the cart was still loading, and the shop stayed that way until the page was reloaded. It couldn't be made to happen again, so the cause isn't known. The likeliest was a node that was still starting, which answers with an empty 503, and `apiFetch` now waits as its `Retry-After` says and asks again for a read, so that cause is handled. A list whose first load fails any other way, such as a network error or a 500, still keeps the error until an action or a reload, since `usePages`, `usePagedList` and `useLoad` never read it again. The status in the error band, such as "(503)", would say which it was if it happens again.

**Direction.** Wait for it to happen again and read the status. A list that offered to try again, beside its error, would cover any cause without retrying an error that won't go away.

#### #154. The entity log asks for a version again and again while it fails

**Open** · Frontend

`EntityLogApp` builds its target from the URL on every render, and `VersionPanel` loads a version with that target in `useLoad`'s dependencies. When the load fails, its error band re-renders the page, the new target object runs the load again, and it fails again, with no pause, for as long as the failure lasts. Even when nothing fails, showing or dismissing any error band loads the version again.

**Direction.** Depend on the target's kind and ID rather than the object, or make the target once.

#### #155. Removing a cart item drops keyboard focus to the top of the page

**Open** · Frontend, accessibility

`CartItems` moves focus after an item is removed, or its changes notice dismissed, with effects that run when `items` changes. But `CartPage` passes a new array on every render, so the render that starts the action runs them while the item is still there, which clears what they were waiting for. When the reloaded cart arrives, the focused button has gone and focus falls to the document, so a keyboard or screen-reader user loses their place.

**Direction.** Clear each ref only once its item has gone or its changes are cleared, or depend on something stable, such as the product IDs.

#### #156. A slow reload can show an older read over a newer one

**Open** · Frontend

`useLoad.reload` shows whatever its load returns, without checking that it's still the latest, and the load comes from the render the action started in. So in the admin, an admin who saves product A and then picks product B can have A's reload arrive after B's load, and the edit panel goes blank until something else reloads it. `useShopperCart.reload` has the same problem.

**Direction.** Number the reads, as `usePagedList` does, and drop any that isn't the latest.

#### #157. A page turned while an action runs is turned back when it finishes

**Open** · Frontend

`usePages` and `usePagedList` reload with the pages they had when the action started, and the pager and "Show more" aren't disabled while an action runs. So an admin who starts a search rebuild and turns to page 2 is sent back to page 1 when it finishes, and a page added to the dead letters with "Show more" during a replay goes away.

**Direction.** Read the current pages when the reload runs, such as from a ref, or disable paging while an action runs.

#### #158. One failed refresh stops the orders table following a return

**Open** · Frontend

While a return is in progress, `OrdersTable` reloads every second, from an effect that runs when the list changes. A reload that fails leaves the list as it was, so the effect doesn't run again and no more reloads are set. The return then shows as started after it's been restocked and refunded, until the admin does something else.

**Direction.** Set the next reload when one fails too, or reload on an interval while anything is unfinished.

#### #159. The records list can mix up two records written at once

**Open** · Frontend, back office

Each row of `RecordList` is keyed by its topic, time, key and type, which two records can share, such as the same refusal recorded twice for one aggregate in a millisecond. React then warns of duplicate keys, and after a reload one row can show the other's content, or its open details can move to the wrong record.

**Direction.** Key rows by something the server makes unique, such as the record's ID in the index, which `TopicRecord` would need to carry.

#### #160. A photo picked while an action runs is ignored, and can't be picked again

**Open** · Frontend

The photo input is only marked disabled while an action runs, so its picker still opens. `PhotoControls` then skips the upload without clearing the input or saying why, and picking the same file again later fires no change, so the photo still isn't added.

**Direction.** Clear the input when the pick is skipped, and say that another change is saving.

#### #161. The product form fills itself from the update's answer

**Open** · Frontend

`ProductForm.save` loads the form from what `updateProduct` answered, where the frontend's rule is to ignore what a change answers and reload from the server. It works today, since the answer is the product, but it's the one place that trusts an answer.

**Direction.** Fill the form from the product the page reloads after the save.

#### #82. A photo that's uploaded but never added stays in the store

**Open** · Catalog

Adding a photo is two requests: the file is uploaded, and then a product adds its ID. An admin who uploads a file and then closes the page, or whose add is refused, leaves a file that no product names, and nothing ever removes it. Photos are never deleted, since an earlier version of a product can name one, so a sweep could only remove a file that no version of any product has ever named, and only once it's old enough that an add can't still be on its way. The products topic holds every version, so a sweep could read it, as the search does when it's built again, and compare it with the bucket.

#### #83. Lists load each photo at full size

**Open** · Frontend

The shop's list, the cart and the admin's product list show each product's photo at 4rem across, and the orders view smaller still, but each loads the file as it was uploaded, which can be up to 5 MB. Only the shop's gallery shows a photo large. The placeholders are small, so the seeded shop doesn't notice, but a page of real photos would load slowly. Making a smaller copy of each photo when it's uploaded, and serving it at a URL of its own, would fix it, at the cost of a step that can fail between storing the file and adding it.

#### #46. A facet lists only its 20 most common values

**Status:** Accepted. **Area:** search, frontend.

`CartService.findFacets` asks for at most 20 values of each attribute, those most products have first. The catalog's Color has more than that, so a shopper can't pick a rarer color, such as Lilac, until a search or another pick leaves fewer. It keeps the panel short and the count's cost bounded. A fix would be a "Show more" for an attribute, asking for its values alone with a higher limit.

#### #34. The UI doesn't react to other clients' changes

**Open** · Frontend

The cart and availability only refresh after the user's own actions or on page load, although the SSE stream carries what's needed. Notices pushed to shoppers are out of scope (#5). Whether reloading what's on the page, when an event about it arrives, counts as one is for the user to say.

### Code conventions

#### #124. `RecordView` holds the record as JSON

**To confirm** · Back office

`commerce-core/CLAUDE.md` says a view holds domain values and never a wire format, but `RecordView.details` is the record as JSON, as the log writes it, and `level` is a log level's name. It may be on purpose, since a record can be any event from any topic and the back office only shows it *(inferred)*. If so, the rule should say so. If not, the view could hold the record and let the HTTP mapping write the JSON.

#### #125. `RecordService` takes no service log or clock

**To confirm** · Back office

Every other service takes a `serviceLog` and a `clock`, as `commerce-core/CLAUDE.md` says a service does. `RecordService` takes only its `Records`, perhaps because it only reads and has nothing to refuse *(inferred)*. Either it should take them like the others, or the rule should say when a service doesn't need them.

#### #126. Some calls with more than 3 arguments don't name them

**Open** · Sales, back office

The code style says a call with more than 3 arguments names each one, except a same-named variable. Some recent calls don't: `Shopper.create` in `CartService` (twice), `giveCart` and `receiveCart` there, the `Shopper` constructor in `Shopper.create` and `applyEvent`, and the `Recorded` constructor in `Recorded.kt`.

#### #127. `Cart` puts `else` on the brace's line

**Open** · Sales

Domain code puts `else` on its own line after the closing brace, but `applyCartItemQuantityUpdated` and `applyCartItemProductVersionChanged` in `Cart.kt` write `} else {`.

#### #135. `RecordJson` shares its file with `JsonMessages`

**Open** · Messaging

The code style gives each public top-level type a file of its own, named after it, but `RecordJson` is in `JsonMessages.kt`.

#### #136. More calls with more than 3 arguments don't name them

**Open** · Messaging, back office

As in #126: `Recorded` in `LogRecord.kt`, and in the tests, `LogRecord` in `IndexedRecordsTest`, `IndexedRecords` in its `records` helper, and `JsonMessages.operation` in `JsonMessagesTest`.

#### #143. Calls in the API and the app with more than 3 arguments don't name them

**Open** · API, app

As in #126: `RecordedEvent` in `RecordedEvent.kt`, `Record` in `Record.kt`, the product family's and the showcase's services in `Dependencies.kt`, and `PeriodicJob` for seeding in `main.kt`.

#### #144. A comment in `AdminRouting` sits above the wrong route

**Open** · API

"Any entity's events, newest first, and the entity as it was at each of them" is above the `/admin/showcases/{name}/products` routes, but it describes `/admin/entities/{kind}/{id}`, further down.

#### #152. The aggregates' specs put `else` on the brace's line

**Open** · Kafka

As in #127, in `ProductSpec`, `AttributeSpec`, `ProductFamilySpec`, `ShowcaseSpec`, `CheckoutSpec`, `OrderSpec` and `ReservationSpec` (twice).

#### #153. Calls in the topologies with more than 3 arguments don't name them

**Open** · Kafka

As in #126: the `write` calls in `PaymentCallsTopology` and in `AggregatesTopology`'s remove and save, and `addCommands` in `AggregatesTopology.add`.

#### #162. Some elements have two Tailwind classes for the same property

**Open** · Frontend

The frontend's rule is never to give an element two classes that set the same property, since which wins doesn't follow the order they're written. The changes notice in `CartItems` and `NewerVersionNotice` use `border-x-0 border-y-0 border-l-2`. `HEADING` has `m-0`, and legends add `mb-3` to it in `AddVariant`, `AttributeFields`, `FamilyText` and `AttributePicker`. `CartPage`, `ShowMore` and `RecordList` write `m-0` with a margin for one side.

### Build

#### #38. Gradle warns that the Kotlin Gradle plugin was loaded multiple times

**To confirm** · Build

It may be because `commerce-app` applies the Ktor plugin and `commerce-http` the Node plugin, so each subproject gets its own plugin classpath *(inferred)*. Nothing has broken from it so far.
