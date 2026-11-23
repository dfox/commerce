# Plan

This file holds everything that isn't built yet: work in progress, what's planned or proposed, what's out of scope, and the known gaps in what exists. `README.md` and `docs/` describe only what the application does now, so when an item here is done, it leaves this file and its result goes into the docs.

## How to work from this file

This section is for agents as much as people. Read it, and the base prompt in `CLAUDE.md`, before starting on an item.

**Every item has a number**, such as #30, and a status. Numbers are never reused, so a reference to one stays unambiguous. The next free number is **#95**.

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

### #91. Test coverage close to 100%

**In progress** · Build, tests

On 2026-11-17, `./gradlew integrationTest testCodeCoverageReport` measured 95.8% of lines and 79.3% of branches across every module. About 200 of the 397 lines missed are bug guards, the throws for states that should be impossible, and most of the missed branches are their conditions. 27 are the Avro mappings' `else -> unknown(record)`, 33 are `main.kt`, and about 140 are behaviour with no test, such as reading the dead letters' and sales report's cursors, some error mappings in the routes, the `Seeder`'s recovery and some of `KafkaEventLog`'s retries.

**Decisions**

- *2026-11-17:* Bug guards are tested. A test builds the impossible state and checks that it throws, using a small fake where a server would never give the answer.
- *2026-11-17:* `main.kt` is left out of the report. It only reads the environment and starts the servers, which the integrated suite does through `TestServers`.
- *2026-11-17:* Coverage is held by a verification task that CI runs after `integrationTest`, failing below the thresholds reached. `check` doesn't run it, since the report needs the integrated suite's results.
- *2026-11-17:* Each test goes in the lowest module that has what it needs, as for any other test. A branch that no test can reach, such as one the Kotlin compiler adds, is recorded here with why, rather than tested.

**Steps**

- [ ] `commerce-core`: the domain's guards and gaps, then the services'
- [ ] `commerce-avro`: unknown types and the stored mappings' guards
- [ ] `commerce-http`: cursors, error mappings and the routes' gaps
- [ ] `commerce-messaging`, `commerce-infrastructure`, `commerce-search`, `commerce-opensearch`, `commerce-s3`
- [ ] `commerce-kafka`: the repositories' guards, `KafkaEventLog`, the topologies, the sales report
- [ ] `commerce-seed` and `commerce-app`, leaving out `main.kt`
- [ ] Review what's left, and record each branch that can't be reached
- [ ] Add the verification task and run it in CI, and describe it in `docs/build-and-test.md#coverage`, then delete this item

### #93. A shop that looks like a real one

**In progress** · Frontend

The shop works, but it looks like a demo: products in a table, the cart in a column beside them, and about 970 lines of plain CSS shared by every page. A visitor should see something that looks like a real shop, so the design choices underneath are shown in a setting people recognise. The look is based on the [Depot](https://depot.qodeinteractive.com) theme ([a product page](https://depot.qodeinteractive.com/product/rose-holdback/)): a light, minimal shop with plenty of space, large product photos in a grid of cards, small uppercase navigation, a cart link with its count in the header, and a page for each product with its gallery, price, quantity and "Add to cart". We take the feel from it, never its CSS, and it needn't be exact. Depot has features we don't, such as a wishlist, reviews, ratings, "Quick look" and sale badges, and the new look leaves them out rather than faking them, with one exception: featured products, which come from the showcase (#94).

**Direction**

Every page's CSS becomes Tailwind, built by its own CLI beside esbuild in the frontend's `build` script, so Gradle runs it as it does today. The theme's colours, type and spacing are tokens in one stylesheet that every bundle shares, with a dark set. The pages keep their hooks, their reloading and their accessibility. Only what's on the screen, and where, changes.

Grid cards show photos larger and many at once, which makes #83 matter more. The frontend's tests don't see the page, so each stage is checked by running the shop and looking at it, in light and dark, at a phone's width and a desktop's.

**Decisions**

- *2026-11-23:* Tailwind for all the CSS, written as utilities in the TSX, with small components for what repeats rather than semantic classes built with `@apply`.
- *2026-11-23:* The shop and the admin page are restyled together, in stages.
- *2026-11-23:* The shop's list becomes a grid of cards, and each product gets a page of its own.
- *2026-11-23:* Light and dark, following the system's setting as the app does now, although Depot is light only.
- *2026-11-23:* Depot is a basis for the look, not something to copy. Its features that we don't have are left out, except featured products, which come from the showcase (#94).
- *2026-11-23:* The cart keeps the idea of today's collapsed strip as a mini cart, which drops down from the header's cart link, and the full cart gets a page of its own.
- *2026-11-23:* #94 is built before stage 2, so the carousel has the `home` showcase to show.
- *2026-11-23:* The fonts are bundled with the frontend and served by the server, never loaded from a font service, so everything stays on one origin.

**Steps**

The work is large, so it's done in stages, each leaving every page working.

- [x] Tailwind in the build, the theme's tokens with their dark values, and Jost, bundled. The old stylesheet is imported into the `base` layer, so Tailwind's utilities win over it, and Tailwind's reset waits for the last stage. `ActionButton` has variants, and pages that pass none keep the old look. Other components, such as inputs, badges and cards, are made in the stage that first needs them.
- [ ] #94, the showcase, so the carousel has something to show.
- [ ] The shop's header, with the shop's name, search, the language switcher and the cart's count, and its home: a carousel of the `home` showcase above a grid of product cards, with the facets beside it and the pager below.
- [ ] A page for each product, a bundle of its own at `product.html?id=…`, so there's still no router. It needs `GET /products/{id}` in the shop's routes, returning what the list returns for one product. It shows the photos, price, availability, description, attributes and a quantity with "Add to cart".
- [ ] The cart and checkout, moved out of the column beside the list. The header's cart link opens a mini cart, which lists each item's name, quantity and line total, the total and a Checkout button, as the cart's collapsed strip does now. The full cart is a page of its own, `cart.html`, with the product changes and their Dismiss buttons, the checkout's timer and payment, and the notices such as "Order placed".
- [ ] The admin page: the product list, the product form with its attributes, photos and history, the attributes view, orders and returns, sales and revenue.
- [ ] The event log and the entity log, then delete `index.css`, turn on Tailwind's reset, and take the old look out of `ActionButton`. Then delete this item, and describe the result in `docs/frontend.md`, which describes the move while it's under way.

### #94. A showcase of featured products

**In progress** · Catalog

A real shop's home page opens with a few products it wants you to see. The new look (#93) puts them in a carousel above the grid, and an admin should choose them, in order, without a deploy. A flag on each product could say which are featured, but it couldn't say in what order, and a limit on how many would be a rule across every product, which this project doesn't make. So the featured products are an aggregate of their own, a `Showcase`: a named, ordered list of product IDs, in the catalog context.

**Direction**

- `domain.catalog.showcase.Showcase`, holding its name and `products: List<ProductId>`. Its commands are `addProduct`, `removeProduct` and `reorder`, as a product's photos are reordered, and its errors are conditions such as `ProductAlreadyShown`, `ProductNotShown` and `ShowcaseFull`. The limit is `MAX_PRODUCTS = 8`, a constant in its companion. Its events are `ShowcaseCreated`, `ShowcaseProductAdded`, `ShowcaseProductRemoved` and `ShowcaseProductsReordered`.
- A showcase is found by its name, a `ShowcaseName` value class with an `of` factory, as a product is by its SKU. The repository makes its ID from the name with `newId(name)`, so a second create with the same name is refused by `uniqueKeysOf`, as a duplicate SKU is. Only `home` exists for now. The `Seeder` creates it with 8 of the catalog's products, named by SKU in `catalog.json` so every seed picks the same ones, and the tests' `Fixtures` create it too. A change to a showcase that doesn't exist is refused as `ShowcaseNotFound`, rather than creating it, since an edit then always has a version to check.
- Edits are optimistic: each carries the version the admin saw, so two admins editing at once can't overwrite each other, as with the product form.
- `ShowcaseService` checks that a product exists before adding it, since that check spans aggregates, as the cart's does. Reading returns a `ShowcaseView` holding the products as they are now. Products are never deleted (#4), so a showcase can't name one that's gone.
- Everything an aggregate needs: its topic, its Avro IDL and schema history, a stored record and an `AggregateSpec` in `StreamsAggregates`, its events in `api.Event` and the frontend's `LogEvent`, and the entity log. Like an attribute's, its events show only in its entity log, not on the live stream.
- `GET /showcases/home` for the shop, and admin routes to add, remove and reorder.
- On the admin page, a "Featured" panel lists the showcase with Earlier, Later and Remove buttons, as the photos panel does, and each product has a button that features it.
- In the shop, a carousel shows the products in order, the first one first. It moves only when the shopper asks, with Previous and Next buttons and a `role="status"` region saying which product is showing, since one that moves by itself is hard to read and to use with a keyboard. It's built with the shop's new home, in #93.

Docs to update when it's done: `docs/domain.md`, `docs/contexts.md`, `docs/events.md`, `docs/http-api.md` and `docs/frontend.md`.

**Decisions**

- *2026-11-23:* An aggregate named `Showcase`, rather than a flag on each product.
- *2026-11-23:* A showcase holds several products, shown in a carousel.
- *2026-11-23:* Showcases have names, so there can be more later. There is one for now, named `home`, read at `GET /showcases/home`.
- *2026-11-23:* A showcase holds at most 8 products.
- *2026-11-23:* The carousel moves only with its Previous and Next buttons, never by itself.
- *2026-11-23:* Seeding fills `home` with 8 products, so nothing is hardcoded in the frontend.

**Steps**

- [x] The domain: `Showcase`, `ShowcaseId`, `ShowcaseName`, its events, errors and repository, with tests
- [x] Avro: the topic's IDL, the stored record and their mappings, with examples, and the schemas recorded
- [x] Kafka: the topic's spec, `ShowcaseSpec` in `StreamsAggregates`, `StreamsShowcaseRepository`, with tests
- [x] `ShowcaseService` and `ShowcaseView`, with tests, wired in `Dependencies`
- [x] HTTP: `GET /showcases/home` and the admin's routes, their errors, the events in `api.Event` and the entity log, and the frontend's mirrors, with tests
- [x] The `Seeder` fills `home` with 8 SKUs from `catalog.json`
- [x] The admin's Featured panel and each product's Feature button
- [ ] A green path in `ServerTest`, the docs, and `./gradlew check` and `integrationTest`; then delete this item and tick #93's step

## Planned and proposed

### #80. Who acted

**Proposed** · Operations

Nothing records who or what acted, which we'll want once there are users. The actor would go beside the correlation ID, in each record's headers, as [Following a request](docs/processes.md#following-a-request) describes, in steps. Before there are users, we can already record what kind of thing acted: a shopper holding a cart, the admin page, a periodic job, the processor's webhook or a subscription. Without authentication, "the admin page" says which routes were used, not who used them. When users come (#3), the edge fills in who, and nothing after it changes. An actor the business cares about, such as who approved a refund, would be a field on that event instead, since then it describes the change. Topics are kept for good, so an actor would be an opaque user ID, never an email or a name.

## Out of scope

### #1. Real payment

**Out of scope** · Payments

`FakePaymentProcessor` decides each payment from a test card's token, and no money moves. It saves each call as the one webhook it sends, straight to the topic, so a webhook is delivered once, in order, as soon as it's saved. A real vendor keeps its own database and delivers webhooks over HTTP, at least once and sometimes out of order. A webhook only reaches the topic, never sales directly, so a real endpoint would put it there.

### #2. A database

**Out of scope** · Storage

Kafka is the store: every aggregate is saved as its events in its topic, and Kafka Streams keeps each one's current state in its stores, which Kafka backs up, with a copy on every node. The product search is in OpenSearch, as a read model that's built again from the products topic, never as a record of truth.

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

### Seeding

#### #92. A product drawn again keeps its earlier generated image

**To confirm** · Seed

Seeding removes a product's placeholder once its generated image is added, since the placeholder's ID comes from the SKU alone. An earlier generated image's ID comes from bytes that are gone once the image is drawn again, so the seed can't tell it from a photo an admin added, and the product keeps both. Removing it would need the seed to remember which photos it added, such as in a note on the product or a file beside the images. See [Domain](docs/domain.md).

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

A cart left for 30 days expires, and it's removed from every node's copy. But the carts topic keeps its events, since Kafka can't drop one key's records, so the topic grows with every cart ever made. The task that saves carts also keeps that each expired cart's ID was used, so it can't be used again, which is one small value per expired cart. See [Guest carts](docs/domain.md#guest-carts-and-how-they-expire).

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

#### #66. The log and the search index each have one implementation behind a port

**Accepted** · Infrastructure

`EventLog` and `SearchIndex` are ports with one implementation each, on Kafka and OpenSearch, in modules of their own. Another broker is unlikely, so the ports look like a layer of indirection that buys little. They're kept for what else they give:

- Test doubles wrap a real log by delegation to simulate what a real server won't do on demand: `UnreadableRecordLog` can't decode a record, and others fail a poll. They test retries and dead letters.
- The subscriptions, in `commerce-messaging`, and the product search, in `commerce-infrastructure`, see only the ports, so the compiler keeps the broker out of the code that runs the services.
- They're small.

The repositories aren't written against a port. They're in `commerce-kafka`, since they save through Kafka Streams topologies, which are Kafka's own, so a broker without Streams would need repositories of its own.

**Decisions.** *2026-11-13: keep the ports when the in-memory implementations were dropped (#58), so infrastructure still sees only them, and a test fake can wrap a real one.* *2026-11-15: keep them, rather than having the repositories use Kafka directly.* *2026-11-16: move the repositories into `commerce-kafka`, saving through Kafka Streams, which the log's port can't describe.*

#### #79. A correlation ID can only be found by searching the logs

**Open** · Operations

Every record a request causes carries its correlation ID, as [Following a request](docs/processes.md#following-a-request) explains, and so does each line `EventLogger` writes. But Kafka can't find records by a header, so finding what one request caused means searching the logs. A support view would need an index of records by correlation ID, likely in OpenSearch, built by a subscription to every topic. One request's ID also covers only one click: a shopper's whole visit is closer to their cart's ID, which a view could start from instead.

Two reports don't carry the ID yet: `PeriodicJobFailed`, which is reported outside the run, and Ktor's own errors, which aren't on any topic (#28).

**Decisions.** *2026-11-17: start with the request ID, in metadata that has room for the actor (#80), rather than with users and the actor.* *2026-11-17: accept a client's ID when it's a UUID, so a client that loses its connection still knows the ID of the request it sent, and make one otherwise. A small plugin of our own rather than Ktor's `CallId`, since the ID has to be in the coroutine context anyway. A typed ID on `LogRecord` rather than a map of metadata, and a field in the logger's JSON rather than the MDC, since the logger logs records, not requests.* *2026-11-17: call it a correlation ID, `CorrelationId` and `X-Correlation-ID`, rather than a request ID, since a periodic job's run or a subscription's work gets one too, with no request behind it.*

#### #15. A search index ahead of its topics isn't noticed

**Accepted** · Infrastructure

An OpenSearch index kept while Kafka's topics are deleted still finds products from before, which the services leave out, so pages come back with gaps until `reset.sh` deletes it. Reset them together.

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

#### #78. The sales report's lag leaves out what Streams has buffered

**Open** · Reporting, operations

The dashboard's and `bench.sh`'s `sales-lag` is Kafka Streams' own lag for the sales report, which counts only the records it hasn't fetched. Streams fetches ahead, and keeps up to a thousand records a partition until it processes them, so a report that's well behind can show a lag of none. The subscriptions had the same problem, which each consumer's own backlog gauge fixed, but Streams doesn't say how many records it holds.

**Direction.** The report already records, in its store, the offset of the last record it counted in each partition of sales' log, which a rebuild compares with the log's ends. A gauge could do the same, asking for the ends as it's read. Commit markers take offsets that are never counted, so it needs the same care with the last offset that `awaitCaughtUp` takes.


#### #30. Several servers can run, with some limits

**Accepted** · Cluster

Kafka Streams shares the aggregates' partitions out between the nodes, and each consumer group the subscriptions'. See [Running as a cluster](docs/cluster.md). What's left open:

- **One node sweeps.** Expiry and recovery run on whichever node the sweeper group gives its one partition, which is enough while one node keeps up with them.
- **The sales report is counted by one task**, since the totals and the order of the best sellers span every sale.
- **The partition count is fixed at 12**, which is also the most nodes that can share the work, since keys would move if it changed.
- **A node that crashes holds saves up for about 10 seconds.** Its tasks and partitions move once its sessions with the broker run out, and saves to them wait until then. A node that stops cleanly hands them over at once.

#### #57. A load test still shares one laptop

**Open** · Load testing

`./bench.sh` makes runs repeat, as [Comparing settings](docs/shoppers.md#comparing-settings) explains: every run starts afresh and warms up, and the settings take turns over rounds. On 2026-11-15, four heavy runs of two settings were within about 3% of each other, where two runs of one build had differed by twice. That's on a laptop with nothing else busy, though. The shoppers, the three nodes, Kafka and OpenSearch still share its ten cores, which are about 87% busy at `--profile heavy`, so a heavier load or something else running would bring the noise back *(inferred)*. And the script only sees whether macOS recorded a thermal warning, not how long the CPU was held back for heat, which needs `sudo powermetrics`.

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

A node now answers 503 until its Kafka Streams and sales report run, so nothing gets a 500 from a node that's half started, as [Running as a cluster](docs/cluster.md#seeding) explains. What's left is the seed's minute and a half, and the slower minute after it.

**Direction.** Seed several products at once, which is safe since a product's first stock can't be received twice and each SKU is checked in its own partition. Warming a node up before it takes traffic would shorten the slow minute, at the cost of a start that takes longer.

**Decisions.** *2026-11-17: a node answers 503, with Retry-After, until its aggregates and sales report run, and the balancer tries a read on another node when it gets one. Seeding in parallel and warming up are left for now.*

### Bounded contexts

#### #33. Services still use other contexts' repositories

**Accepted** · Services

`SourceRulesTest` keeps each context's domain to what [the context map](docs/contexts.md) allows, but `CartService` and `CheckoutService` read the catalog and inventory directly.

**Direction.** Ports owned by sales, such as "what's available", with adapters in infrastructure, would close this, at the cost of a translation layer for every cross-context call.

### Frontend and API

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

### Build

#### #38. Gradle warns that the Kotlin Gradle plugin was loaded multiple times

**To confirm** · Build

It may be because `commerce-app` applies the Ktor plugin and `commerce-http` the Node plugin, so each subproject gets its own plugin classpath *(inferred)*. Nothing has broken from it so far.
