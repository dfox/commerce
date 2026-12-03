# Plan

This file holds everything that isn't built yet: work in progress, what's planned or proposed, what's out of scope, and the known gaps in what exists. `README.md` and `docs/` describe only what the application does now, so when an item here is done, it leaves this file and its result goes into the docs.

## How to work from this file

This section is for agents as much as people. Read it, and the base prompt in `CLAUDE.md`, before starting on an item.

**Every item has a number**, such as #30, and a status. Numbers are never reused, so a reference to one stays unambiguous. The next free number is **#117**.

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

### #3. Users and authentication

**In progress** · HTTP

Admins and shoppers sign in to Keycloak, and a shopper who hasn't is anonymous: a random shopper ID in a sealed session cookie. Signing in moves the anonymous cart to the account, merging it into the account's when no checkout holds either. `/admin` takes an admin's session or a service account's bearer token. Nothing yet says who acted (#80).

Identity is a generic subdomain: every shop needs it and none is better for building its own. So an OpenID Connect provider, Keycloak, would run beside Kafka, OpenSearch and SeaweedFS, and hold the emails, names and passwords. The shop would only see an opaque user ID and the user's roles. That keeps personal details out of the topics, which are kept for good.

Steps, each leaving `./gradlew check` and `./gradlew integrationTest` passing:

- [x] Anonymous shoppers own carts: `ShopperId` in the sales context, a cart's owner in `CartCreated`, and a lookup from a shopper to their open cart. Services take the shopper, and refuse a cart or checkout it doesn't own. The sealed session cookie, `COMMERCE_SESSION_KEY` and the start scripts' random key. `POST /carts` issues an anonymous shopper, routes take the shopper from the session, and the shop asks for its cart rather than keeping a cart ID. These go together, since services that need a shopper need routes that have one.
  - [x] Domain (`ShopperId`, `Shopper`, `Cart.owner`), Avro and schema history, the shoppers topic, `ShopperSpec` and `StreamsShopperRepository`, the services taking a shopper, the session cookie and routes, `COMMERCE_SESSION_KEY` in `main` and the start scripts. Main code compiles, and the core, avro, messaging and HTTP tests pass.
  - [x] The commerce-kafka tests, the integrated suite, `commerce-shoppers` (each simulated shopper keeps its cookie) and the frontend (no cart ID kept; a visitor's first item makes the cart).
  - [x] Docs: [Shoppers and their carts](docs/design/domain.md#shoppers-and-their-carts), [Sessions](docs/design/http-api.md#sessions), the routes, the frontend, the topics, the cluster and the README.
  - [x] `./gradlew check`, `integrationTest`, `testCodeCoverageVerification` and `:dokkaGenerate`.
- [x] Keycloak: the service in `compose.yaml`, on localhost:8180, and `keycloak/commerce-realm.json`, imported when the container is made, with no volume. The realm has the `admin` role; the `commerce` client for the authorization code flow, whose ID token carries the realm roles as `roles`; the `commerce-shoppers` client, whose service account has `admin` and whose tokens name `commerce` as their audience; and the dev users `admin` and `shopper`, whose passwords are their names. Registration is off. `start.sh` and `start-cluster.sh` wait for the realm. Both flows were tried by hand with curl.
- [x] Admins sign in, and the simulated admin signs in as a service account. These go together, since `ShoppersTest` runs the simulated admin, which `/admin` would otherwise refuse.
  - [x] `Keycloak` in `commerce-http`: the authorization code flow, written out rather than Ktor's OAuth provider, whose `state` isn't tied to the browser unless we add that ourselves, with PKCE and a nonce, and checking tokens against the realm's keys. `/auth/sign-in`, `/auth/callback` and `/auth/sign-out`. An admin's session is a cookie of its own, `commerce-admin`, beside the shopper's, so signing in to `/admin` doesn't take a visitor's cart away. `/admin` and `/events` take an admin session or a bearer token with the `admin` role, and the admin pages send a visitor with no session to sign in.
  - [x] `KEYCLOAK_URL`, `KEYCLOAK_CLIENT_SECRET` and `COMMERCE_URL` in `main` and the start scripts. The admin page's sign-out button, and a request answered 401 sending the page to sign in.
  - [x] `commerce-shoppers` gets the admin's token with the client credentials grant. Test fixtures in `commerce-http` seal admin cookies and sign tokens with a test key, for the route tests and the integrated suite.
  - [x] Docs ([Signing in](docs/design/http-api.md#signing-in)), `check`, `integrationTest`, coverage and Dokka.
- [x] Shoppers sign in: the same flow from the shop, the anonymous cart moving to the account, and the merge process, waiting for a checkout to end.
  - [x] Domain: `Cart.changeOwner` (`CartOwnerChanged`, allowed while a checkout holds it, so the checkout moves with it), `Cart.merge` (`CartItemsMerged`, adding quantities, capped, and remembering the carts merged in, so a merge that stopped part way can't be added twice) and `Cart.mergeInto` (`CartMerged`, which removes the cart, as an expiry does). `Shopper.receiveCart` (`ShopperCartReceived`), which makes a cart theirs, as their open cart if a checkout holds it, so a shopper paying when they sign in still sees their checkout, or as one waiting to merge, and `ShopperCartMerged`. Avro, stored records and their history.
  - [x] `CartService.moveCart(from, to)`: the anonymous cart's owner changes first, then the account's shopper receives it. Waiting carts are merged when the account next uses its cart, once no checkout holds either, the way an ended checkout is let go of when the cart is next used, so no subscription has to watch checkouts end. A checkout is the shopper's when its cart's owner is, rather than when it's their open cart.
  - [x] Sign-in from the shop: a sign-in whose page to come back to is under `/admin` makes an admin's session, and any other a signed-in shopper's, whatever their roles. The shopper's session says whether they signed in, `GET /auth/session` tells the shop, and the shop's header has "Sign in" and "Sign out". Signing out clears both sessions.
  - [x] The new events on `/events`, in the frontend's mirror and the entity log, tests, docs ([Signing in with a cart](docs/design/domain.md#signing-in-with-a-cart), [Signing in](docs/design/http-api.md#signing-in)), `check`, `integrationTest`, coverage and Dokka.
- [x] The integrated test that runs the whole sign-in on Keycloak in a container: `SignInOnKeycloakTest`, with `KeycloakTestServer` filling in Keycloak's form.
- [ ] Docs: the README, a design document on identity and sessions, `docs/infrastructure/keycloak.md`, and the operating documents. Delete this item.

**Decisions.** *2026-11-09:* not yet, though authentication for `/admin` may come later. *2026-11-12:* shoppers get guest carts for now, rather than users. *2026-12-02:* both admins and shoppers get accounts. Admins sign in to use `/admin`. Shoppers may sign in, and guest checkout stays. *2026-12-02:* identity lives in an external OpenID Connect provider, not in a context of our own, so the shop only ever holds an opaque user ID. *2026-12-02:* the server runs the authorization code flow, not the browser. On the callback it keeps only the user ID and roles from the ID token, in an `HttpOnly`, `SameSite=Lax` session cookie, and drops the tokens. The pages are served from the same origin as the API, `EventSource` can't send an `Authorization` header, and tokens held by the browser would sit in `localStorage`, so a cookie fits better than a bearer token. *2026-12-02:* the session lives in the cookie itself, signed and encrypted with a key every node shares, since the balancer doesn't keep a client on one node. It's short-lived, because it can't be ended early: removing an admin, or a copied cookie, lasts until it expires. A sessions topic was the alternative, at the cost of a lookup on every request. *2026-12-02:* the provider is Keycloak. It runs from `compose.yaml` in `start-dev` mode with a realm file checked in, which sets up the shop's client, an `admin` role, and a dev admin and a dev shopper. Route tests and most of the integrated suite seal a session cookie with a test key rather than start Keycloak. One integrated test starts it with Testcontainers and runs the whole sign-in. *2026-12-02:* the simulated admin in `commerce-shoppers` gets a token from Keycloak with the client credentials grant, as a service account, so `/admin` also accepts a bearer token with the `admin` role. Browsers still only use the cookie. A client that isn't a browser shouldn't have to fill in a login form, and the service account shows up as an actor of its own (#80). *2026-12-02:* a visitor who hasn't signed in gets an anonymous identity from our server, not from Keycloak: a random shopper ID in a sealed cookie. A cart belongs to a shopper from the moment it's made, and a request may only use the carts and checkouts its session owns, so a cart's ID stops being what lets someone use it. Signing in moves the anonymous shopper's cart to their account. The anonymous cookie lasts about as long as a cart does, much longer than an admin's session, which is safe because it reaches only that visitor's own cart. Every guest is then an actor of their own (#80). Making a Keycloak user for every visitor was turned down. *2026-12-02:* Keycloak has one role, `admin`, and shoppers have none. Whether a shopper is anonymous or signed in is a fact about their session, not a role, so a session is an anonymous shopper, a signed-in shopper, or an admin, who may be the service account. Splitting admins' work into roles waits until something needs it. *2026-12-02:* when an anonymous shopper signs in and their account already has an open cart, the anonymous cart's items are added to the account's cart and the anonymous cart is closed, as a small process across the two aggregates. Letting the newest cart win, or the account's, would lose items a shopper just added. *2026-12-02:* a visitor gets an anonymous shopper ID only when they first need one, which is when they make a cart. Browsing sets no cookie and crawlers don't make IDs, and a read that changes nothing is recorded as a visitor with no ID (#80). *2026-12-02:* the sales context owns `ShopperId`, since only carts and checkouts refer to a shopper. One type covers both kinds: an anonymous shopper's ID is random, and a signed-in shopper's is their Keycloak `sub`, so the domain never knows which it has. Each shopper has one open cart, which the server finds from the session through a lookup from shopper to cart, so the browser stops keeping a cart ID. *2026-12-02:* the merge adds quantities, capped at `Cart.MAX_QUANTITY`. If a checkout holds either cart, the merge waits until that checkout ends, so it never changes a held cart. If the checkout completes, the other cart becomes the account's open cart and nothing is merged. If it's cancelled or expires, the merge goes ahead. The checkout moves to the account at once, so a shopper who signs in halfway through paying can still finish. *2026-12-02:* an admin's session lasts an hour, renewed with each request, and never more than 8 hours after signing in, since it reaches everything and can't be ended early. A shopper's session, anonymous or signed in, lasts 30 days, renewed with use, to match a cart's age when it's reaped, since it reaches only that shopper's own cart and checkouts. *2026-12-02:* every node reads the key that seals sessions from `COMMERCE_SESSION_KEY`, and refuses to start without one rather than fall back to a key anyone could read in the repository. `start.sh` and `start-cluster.sh` make a random one when it isn't set and give all the nodes the same one, so a restart signs everyone out unless it's set. Tests use a fixed key. *2026-12-02:* signing out clears our cookie and ends the Keycloak session too, through Keycloak's logout endpoint, or signing in again would happen without asking and signing out would seem not to work. A shopper who signs out becomes a visitor with no cart, and their cart stays with their account. *2026-12-02:* no carts are kept from before shoppers owned them. The topics are wiped, and `CartCreated`'s older schemas are dropped from the history, so a cart's owner is never null. Claiming old carts, or giving them an owner no one could have, were turned down as more than a demonstration needs. *2026-12-02:* a `Shopper` aggregate in the sales context holds each shopper's cart ID, so one cart per shopper is checked by its version. Making or claiming a cart is a process of two saves: the cart first, whose owner refuses a second claimant, then the shopper. A note from shopper to cart in the state topic was turned down, since two carts made at once couldn't be refused, and so was a claim that always copies items into the shopper's own cart, which would undo the decisions above.

## Planned and proposed

### #80. Who acted

**Planned** · Operations

Nothing records who or what acted, which we'll want once there are users. The actor would go beside the correlation ID, in each record's headers, as [Following a request](docs/design/processes.md#following-a-request) describes, in steps. Before there are users, we can already record what kind of thing acted: a shopper holding a cart, the admin page, a periodic job, the processor's webhook or a subscription. Without authentication, "the admin page" says which routes were used, not who used them. When users come (#3), the edge fills in who, and nothing after it changes. An actor the business cares about, such as who approved a refund, would be a field on that event instead, since then it describes the change. Topics are kept for good, so an actor would be an opaque user ID, never an email or a name.

**Decisions.** *2026-12-02:* the actor shows in the logs and beside each event in the admin's entity history. *2026-12-02:* user accounts (#3) are to be thought through first, so the actor can name users from the start rather than only kinds of actor. *2026-12-02:* `commerce.actor` names who started the work, set from the session at the edge, such as `shopper:<ShopperId>` or `admin:<userId>`, and carried along with the correlation ID through subscriptions and replays, so `StockCommitted` says the shopper who paid. A periodic job, or a subscription handling a record with no actor, is its own origin, and a request with no session is a `visitor`. The correlation ID can't stand in for it, since a client may choose its own, while the actor comes from a session our server sealed. *2026-12-02:* a second header, `commerce.via`, names the subscription or job that wrote a record, if one did, so a cart's history can still tell the shopper's own changes from those a process made. The immediate actor alone was the alternative, with the origin found through the correlation ID.

### #116. Tests in a real browser

**Proposed** · Build

Nothing runs the shop in a browser. The frontend's tests run in Node, on logic that needs no DOM, and the integrated suite drives the API through Ktor's test host. So what only a browser does goes untested: the pages themselves, the cookies a browser keeps or refuses, `SameSite` and redirects, the admin page sending itself to sign in on a 401, and the shop's "Sign in" and "Sign out". `SignInOnKeycloakTest` already plays a browser by hand, finding Keycloak's form with a regex and carrying its cookies itself, which breaks if Keycloak's page changes and doesn't show what a real browser would do.

Playwright could drive a real browser through a few whole journeys: buying something, signing in with a cart, and an admin editing a product. They'd sit beside the integrated suite's green paths, not replace the route and service tests, since a browser test is slow and has more ways to fail for reasons that aren't the code's. Playwright has a Java API, so the journeys could run in the integrated suite against a node listening on a real port, as `MetricsTest` starts one, rather than as a second test runner in Node. Either way, CI would download a browser, and the frontend's rule against adding a test library would need revisiting. Keycloak only sends browsers back to `http://localhost:8080`, so the node would need that port, or the test's realm another redirect.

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

### #115. Shoppers are never removed

**Open** · Sales

A visitor's first item makes them a `Shopper`, which holds the cart they're using. A cart left for 30 days expires and is removed from every node's copy, but its shopper isn't. Most visitors never come back, so the shoppers in every node's copy grow with every visitor who ever added something, which is what removing expired carts was meant to stop. Each is small, an ID, a cart ID and a version, but it's one for every visitor for good.

A direction: when a cart expires, a process removes its shopper too, if the shopper still names that cart, as an anonymous shopper's session would have run out by then. A signed-in shopper may want keeping, once there are any, since their ID comes back. Removing one the way an expired cart is removed would keep their ID used, which is fine, since an anonymous shopper's ID is never made again.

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

Every record a request causes carries its correlation ID, as [Following a request](docs/design/processes.md#following-a-request) explains, and so does each line `EventLogger` writes. But Kafka can't find records by a header, so finding what one request caused means searching the logs. A support view would need an index of records by correlation ID, likely in OpenSearch, built by a subscription to every topic. One request's ID also covers only one click: a shopper's whole visit is closer to their cart's ID, which a view could start from instead.

Two reports don't carry the ID yet: `PeriodicJobFailed`, which is reported outside the run, and Ktor's own errors, which aren't on any topic (#28).

**Decisions.** *2026-11-17: start with the request ID, in metadata that has room for the actor (#80), rather than with users and the actor.* *2026-11-17: accept a client's ID when it's a UUID, so a client that loses its connection still knows the ID of the request it sent, and make one otherwise. A small plugin of our own rather than Ktor's `CallId`, since the ID has to be in the coroutine context anyway. A typed ID on `LogRecord` rather than a map of metadata, and a field in the logger's JSON rather than the MDC, since the logger logs records, not requests.* *2026-11-17: call it a correlation ID, `CorrelationId` and `X-Correlation-ID`, rather than a request ID, since a periodic job's run or a subscription's work gets one too, with no request behind it.*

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
