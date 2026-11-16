# Running as a cluster

[← README](../README.md)

One server is easy to reason about. Every save goes through one process, so a lock in memory is enough to keep two requests from clashing. The moment you run a second copy, that's no longer true, and most of what follows is about getting those guarantees back.

Several copies of the server can run against one Kafka and one Redis, and `./start-cluster.sh` runs three of them behind a balancer. A single server works exactly the same way, as a cluster of one. [#30 in the plan](../PLAN.md#30-several-servers-can-run-with-some-limits) lists what's still open.

## What a partition is

A topic isn't one long list of records. Kafka splits each topic into partitions, and each partition is a list of its own that only ever grows at the end. A record's place in its partition is its offset.

Which partition a record goes to depends on its key. Each topic's key is set in `TopicSpecs`: a domain event's key is its aggregate's ID, an integration event has a key of its own, such as its order's ID, and an operation's key is the service that reported it. The log hashes the key and takes the remainder after dividing by the number of partitions. So every event with the same key lands in the same partition, every time.

That's where order comes from. A partition keeps its records in the order they were written, but there's no order between partitions. Say a shopper adds a lamp to their cart and then changes the quantity to two. Both events have the cart's ID as their key, so they're in one partition, in that order, and everyone who reads the topic sees them that way. Another shopper's cart may well be in a different partition, and a reader can see its events before or after the first cart's. That's fine, since nothing depends on the order of two different carts.

Partitions are also how the work is shared out. A consumer group gives each partition to one of its members, so 12 partitions can be split among as many as 12 readers, each working through its share in order. That's why the number of partitions is also the most nodes that can share the work.

The number can't change once the topics are made. A key's hash stays the same, but the remainder changes with the count. With 13 partitions, most keys would land somewhere new, and a cart's old events would sit in one partition while its new ones went to another.

The code mostly says stream rather than partition. `EventLog` is meant to work on any broker, and a stream is the part of a log that keeps its records in order, which on Kafka is a partition. A stream is named after its partition's number, such as `p7`, and a position such as `p7@12` is offset 12 in partition 7.

Every topic has the same number of partitions and hashes keys the same way, so a partition's number means the same set of keys in every topic. That's what a node owns, as the next section explains.

## Each entity has one owner

Every entity is owned by one node at a time, and only its owner saves it. Ownership follows the broker's partitions, so there's no second hashing scheme to keep in step with Kafka's.

All topics have the same number of partitions, 12, fixed when the topics are made. A node that owns partition 7 owns partition 7 of every topic, and so it owns every entity whose key lands there. The server refuses to start on topics with any other count.

Kafka hands the partitions out. Every node joins one consumer group on a coordination topic with 12 partitions, `commerce.ownership`. The partitions a node is assigned are the ones it owns. When a node joins, leaves or dies, the group rebalances within seconds.

`EventLog.streamOf(event)` says which partition an event goes to. The Kafka log picks the partition itself, using the same hash as Kafka's default partitioner, and sets it on the record, so the two can't disagree.

Owning whole partitions keeps three things that a single server relies on:

| | Why it needs one writer per partition |
|---|---|
| Order | Events with the same key stay in order because only one node writes their partition |
| The copy in Redis | Each repository's projection writes one partition's events in order, and the store records how far it has got by stream, which is a partition |
| Fencing | A node can be paused, lose its partitions, and carry on when it wakes as if it still owned them. Readers of the log, and Redis, both refuse what it writes then, partition by partition, as below. |

The version check stays on the owner. A save checks the aggregate's version against the store while holding its lock in memory, and then appends its event. So a command handled on an out-of-date read gets a conflict, and the services handle it just as they would on one server.

There's one catch when a partition changes hands. The previous owner may have saved an event without projecting it into the store yet. If the new owner checked its first save against the store straight away, it would read an older copy and accept a second event with the same version. So a node that has just taken a partition over runs its projection before its first save there.

The old owner has a catch of its own. A save waits until its node has projected the event, but a node only projects the partitions it owns. If the partition moves away in between, the wait could never end, and the node can't tell whether the new owner will count its event. So the save throws `StreamMoved` at once. The new owner projects the event if it counts. That's most likely while nodes are starting together, since the partitions are shared out again as each one joins, and it's then that they seed the shop. So the seed tries a step again when it hits `StreamMoved`, and the second try goes to the partition's new owner, which finds the product or attribute if the first try counted, as a later start would.

With one node, it owns every partition. `SoleOwner` owns everything and neither claims nor fences, which is how most tests run, each on topics of its own.

## Claiming a partition

A claim gives an epoch. When the ownership group assigns a node a partition, `KafkaOwnership` claims it in Redis, through `StoreClaims`, which returns an epoch higher than any before. It then writes a claim marker with that epoch to the partition in every topic, and only then counts the partition as owned. `Ownership.owned()` gives each owned stream's epoch, and every write the node makes for that stream uses it: records in the log, the projection's writes to the store, and `StreamOwners`.

Claims are kept in Redis, which is why Kafka needs Redis. Epochs must only ever go up, and a counter in memory would start again below the claims already in the topics after a restart. So a node on Kafka refuses to start without `REDIS_URL`. It refuses to start without `OPENSEARCH_URL` too, because the product search has to be shared. Each node's subscription indexes only the products in the partitions it owns, so a search in each node's memory would find only those. If a node's claim fails, because Redis can't be reached for example, it leaves the group and joins again until it owns its partitions.

## Fencing a node that doesn't know it lost its partitions

Here's the scenario that keeps distributed systems people up at night. A node stops for a long garbage collection pause. While it's frozen, the group decides it's dead and gives its partitions to another node. Then the first node wakes up, with no idea any of this happened, and finishes the save it was in the middle of.

Kafka has no way to append only if a condition holds, so it can't refuse that stale owner's write. Instead, the write reaches the topic, and no reader counts it.

Each record carries its writer's epoch in a Kafka header, so the Avro schemas don't change. A record written by something that never claims a stream, such as a report on the operations topic, has no epoch and is never fenced off. That way writers that don't need fencing don't need claims either.

Every reader leaves out stale records, through `StreamEpoch`. In a stream, a record written with an epoch lower than a claim marker before it isn't delivered, and claim markers never are. That holds in both logs, for `readAll`, consumers and `follow`, and `EventLogContract` holds them to it.

Positions carry the epoch in force. `PartitionOffset` has an epoch, written into its text only when there is one. A projection that starts from the store's position, or a consumer that starts from its group's committed offset, whose metadata holds the epoch, knows which claim it's under without reading the partition from the start. `follow` starts near the end without one, so it can show a fenced record until it reads a claim marker. That's [#29 in the plan](../PLAN.md#29-the-live-event-log-can-show-a-write-that-was-fenced-off).

A writer checks its claim after writing. Once the log has a record, `AggregateLog.record` asks `Ownership.holds`, which reads the partition's latest claim from Redis. If no later claim has been made, any later claim marker comes after the record, so the record is kept. If one has, the save fails. The record may still have come before the marker and be kept, so it's treated like a confirmation that was lost: the caller sees a failure, a repository marks the aggregate unsure, and a translator doesn't acknowledge its event, so the new owner translates it again. A record is never counted as saved and then left out. The price is one read from Redis per save, which is much cheaper than reading the topic again.

What's never delivered counts as handled. A consumer commits past claim markers and fenced records, with the epoch in force there, and an acknowledgement may skip records the last poll fenced off. A claim marker counts toward a group's backlog until its next poll.

Redis refuses a stale write itself. `StoreChanges.fence(log, stream, epoch)` makes a write refuse to go ahead if the stream has been claimed with a later epoch, and Redis checks it with `WATCH` and a transaction. A transaction that has begun always ends. A caller that stops waiting doesn't cancel it, and one that fails partway is discarded, since a connection left inside a transaction would refuse every write after it. Each repository's projection reads and writes only the streams its node owns, fences every write with their epochs, and reads its positions again whenever ownership changes, since another node may have moved a stream on in the meantime.

Neither check uses a timestamp. Epochs come from a counter in Redis, and order comes from the log, so clocks that drift between machines can't cause trouble here.

## Saves go to their owner

Every repository's `save` goes to the owner. The repositories that change only by saving an event, which is all of them but stock and the payment processor, extend `EventSourcedAggregateRepository`. A repository's `save` does its checks and records the event inside `saving(event) { … }`. If this node owns the entity's partition, that takes the entity's lock and runs the block here. Otherwise it sends the event to the owner, whose copy of the same repository runs its `save` there, with the same version check, and it reads any refusal back as the same domain error. So the services never know there's more than one node. The base class registers the path that other nodes send saves to, so a repository can't save on one node and forget to answer the others, and `SourceRulesTest` checks that every `save` goes through `saving` rather than plain `withLock`, which would save on whichever node it ran on.

Stock is the tricky case. `InventoryRepository.change` takes a `StockChange`, a sealed class in the domain with one case for each of `InventoryItem`'s commands. That way a command can be sent to the product's owner and handled there, under its lock. A function couldn't be sent over the wire. A stock change is a save too, just one whose event is decided at the owner, so the repository saves it the same way. It declares the kind of save with `saves`, which `EventSourcedRepository` gives any save about one key, handing it the request's key, how to write the request for the wire, the error family a refusal is read back as, and its own `change`. Then `change` does its work inside `saving(changes, productId to change) { … }`, which runs the block here under the product's lock if this node owns the product, and sends the request to the owner otherwise, whose `change` runs it there. `saves` registers the path the owner answers on, so the inventory repository never mentions nodes, and its `change` can't work on one node and be forgotten on the others. `saving(event)` is built the same way, with a declaration whose request is the event and whose owner calls `save`.

The payment processor works like a vendor, which only makes calls about the same thing take turns. Each webhook is keyed by what its call was about: an authorization by the payment's reference, a capture or void by the authorization, and a refund by the capture. The node that owns that key answers the call, under the key's lock, so payments for different checkouts are made at once, on whichever nodes own them, while two captures of one authorization, or two refunds of one capture, still take turns. Each call records one webhook, so it's a save as well, made with `saving` like a stock change. Unlike a stock change, a call answers with something, such as an `Authorization`. So `saves` can also be handed how to write an answer for the wire, and the processor answers each call as a `ProcessorAnswer`. A declined card is an answer as well, so the owner never refuses a call. Like the inventory repository, the processor never mentions nodes. Its lookups are reads, like any other.

`StreamOwners` keeps track of which node owns each partition, in the store. Each node records its address against every partition it owns, once a second, fenced by its claim. If a run fails, because its fence was refused during a rebalance for example, it's reported as `PeriodicJobFailed` and tried again a second later. Other nodes look an owner up there and remember it, and forget it when the owner turns out to have moved.

Requests go over HTTP, to `/internal/` on the owner, through `HttpNodeTransport`. The owner answers 200 with the result, 409 with what it refused, or 421 if it doesn't own the partition. `ClusterNodes` asks again, every 200ms for about 20 seconds, while a partition has no owner recorded, its owner has moved, or its owner can't be reached. That covers a rebalance.

"Can't be reached" has a narrow meaning here: the connection was refused or couldn't be made in time, so the owner definitely never got the request. A request that may have reached it, but whose answer didn't come back, such as one that timed out, fails instead of being sent again. Receiving or removing stock carries no identity that would let the owner spot it the second time, so sending it again could receive the same delivery twice. The caller sees the failure just as it would a save whose confirmation was lost. Like `/admin`, `/internal` has no authentication, so only the other nodes should be able to reach it.

What goes over the wire is Avro, in `remote.avdl`. A save sends its event as the event's own record. What a save or a stock change refuses comes back as one record for each error class, which `RemoteAvro` maps exhaustively, so a new error doesn't build until it can be sent.

Each node has an address. `COMMERCE_PORT` sets the port, 8080 unless it's set, and `COMMERCE_ADDRESS` sets where other nodes reach it, `http://localhost` and the port unless it's set. Nodes can only find each other with both Kafka and Redis, since they share the store.

## Writes go to their owner too

Sending each save to its owner works, but a checkout shows its cost. Starting one, or completing it, makes a dozen saves, and most of them are in the cart's partition, since a checkout and its reservation are made there. The balancer picks a node at random, so with three nodes a checkout lands on a node that doesn't own its cart two times in three, and that node sends those saves to the owner one after another, each a round trip of its own.

So a node passes a whole request to the owner instead, when the request changes one key and the node doesn't own it. `OwnerForwarding`, a Ktor plugin, looks at each request before routing does. If it matches a route in `KeyedRoutes`, such as `POST /cart/{id}/checkout`, it finds the partition of the ID in the path with `streamOfKey`, and if another node owns that partition, `HttpRequestForwarder` sends it the same method, path, query, `Accept-Language`, `Content-Type` and body, and passes back whatever it answers. The owner handles the request as an ordinary one, so its saves to that partition are made there, under their locks, with no hop. The routes in `commerce-http` don't know any of this happens. Every topic's key is an ID as text, and every topic puts a key in the same partition, so the ID in a path says where its saves go: a cart's routes have the cart's ID, a checkout's ID is made in its cart's partition, an order has its checkout's ID, and a product's and an attribute's routes have their own. `KeyedRoutesTest` checks every entry in the table against the routes the server has, since a route that was renamed would otherwise just stop being forwarded.

It's only an optimisation, so anything unusual falls back to what was there before. Reads aren't forwarded, since the shared store answers them on any node, and forwarding one would add a hop. Neither is `POST /carts`, whose new cart could land in any partition. A request marked with the `Commerce-Forwarded` header is handled where it lands, so there's at most one hop, and if the partition has moved in the meantime, `saving` still sends each save to the new owner. A partition with no owner recorded, or an owner that refuses the connection, means the owner never got the request, so the node that got it handles it itself. The plugin reads the body before routing does, and `DoubleReceive` keeps it, so the route can read it again.

As with a save, a request that may have reached the owner but whose answer didn't come back can't be handled again, since adding an item twice adds it twice. Here it answers 503, saying the request didn't go through as far as this node knows, rather than the 500 that a save whose confirmation was lost gives. A shopper who tries again may still find the first one was done, such as an item added twice, which is the same risk a lost confirmation has.

A node's `StreamOwners` knows it owned every partition when it started alone, and forgets each one it loses when it next records what it owns, a second at most later. Without that, it would go on sending requests about a partition it had lost back to itself.

We measured it with `./bench.sh` on 2026-11-15, two rounds of a heavy run of 2 minutes on three nodes on one laptop, against the commit before:

| | Before | After |
|---|---|---|
| Saves sent to another node | about 70,700 | about 27,700 |
| Starting a checkout, at the median | 60 and 80ms | 57 and 75ms |
| Completing a checkout, at the median | 92 and 120ms | 86 and 113ms |
| Every request, at the p95 | 100 and 133ms | 93 and 124ms |
| The three nodes' CPU | 2.36 and 2.44 cores | 2.33 and 2.41 cores |

The second round was slower for both, with the machine 94% busy rather than 87%, but forwarding was ahead in both, by 5 to 7% on every time. The sends that are left are stock's, about 23,500, since each product's stock is in its own partition, and about 4,000 for new carts. Forwarding didn't save the CPU we'd hoped, about 1%, probably because a forwarded request still costs a hop of its own *(inferred)*.

## A handler's reads ask the owner to catch up

When a handler reads something in another node's partition, it first asks the owner to bring its copy up to date, and then reads the shared store. That way it sees every event the topic had when it asked, as [Processes](processes.md) explains. A list asks every other node. Comparing the copy's position with the end of the topic wouldn't work, since claim markers and fenced records take up offsets that the copy's position never reaches *(inferred)*. Other reads, such as a shopper's, just read the shared store, which every save has written to by the time it returns, whichever node made it.

## Keys kept in one partition

Some checks span more than one entity. Two products can't share a SKU, for example, and a cart can only have one open checkout. On one server, a lock handles that. Across nodes, the trick is to make sure everything such a check needs is in the same partition. So a new entity's ID is chosen to [land in the same partition](#what-a-partition-is) as the key it must be checked or looked up by. One node then saves everything with that key, in order, and the locks and lookups that a single server relies on still hold, with no extra aggregate or topic.

| Kept together | Chosen by | What it makes safe |
|---|---|---|
| Products with the same SKU | `ProductRepository.newId(sku)` | The SKU check, under the second set of locks, sees every product that could have the SKU |
| A cart's checkouts, with the cart | `CheckoutRepository.newId(cartId)` | `OPEN_BY_CART` has one writer, which applies a cart's checkouts in order |
| A holder's reservations | `ReservationRepository.newId(holder)` | The one-open-reservation check, and `LATEST_BY_HOLDER`, are on one node |
| A payment's authorizations, captures and refunds | `FakePaymentProcessor`, which makes an authorization's ID with its reference and a capture's with its authorization | A payment's webhooks are applied in order, so a capture never comes before what it captured |
| A subscription's dead letters | `DeadLetterRepository.newId(subscription)` | The count of those waiting has one writer |

`EventSourcedRepository.idWith(key, random)` draws random IDs until one lands in the key's stream, which takes about as many tries as there are streams. The repository chooses the ID because only it knows how its topic is partitioned, so services call `newId` and not `random()`.

An order has its checkout's ID, so an order, its checkout, its reservation and its cart all end up in the cart's partition. Only each product's stock lives elsewhere. A payment's webhooks are keyed by its checkout's ID, or by an ID made in the same partition, so they share the cart's partition number too. Sales' integration events are keyed by order, so a checkout's, an order's and sales' records with the same key share a partition number too.

A return's ID belongs to one order, so `ORDER_IDS_BY_RETURN` has one writer.

Product sales have one writer for everything: the node that counts them, which the next section describes.

Indexes don't need anything special. Each member of a sorted set belongs to one aggregate, so writes from different partitions add and remove different members.

Fixtures have no IDs of their own. Each product is seeded by the owner of its SKU, which gives it an ID there, and a later start's seed is refused as a duplicate SKU. If a start stopped between saving a product and receiving its stock, the product has never had stock. The next start finds it by its SKU and gives it its stock. A product and its stock have the same key, so they have the same owner. Tests find a seeded product by its SKU.

Nodes starting together share the partitions out a few times while they join, and that can move a product's SKU from a node that hasn't reached it yet to one that's already gone past it. So a node goes through the products it owns again until its partitions stay the same for a whole pass. Attributes are different: there are only six, and a product needs its attributes whichever node seeds it, so every node tries every one, and a second try is refused as already there. A save that another node owns can come back refused, so every repository's refusals, attributes' included, can be sent between nodes.

Seeding still needs the other nodes. Every node tries every attribute, and an attribute that another node owns is saved there. Say all three nodes start together. If each one seeded before its server started, each would send the others its saves, and none of them would answer, since none of their servers were up yet. They'd all give up after about 20 seconds. So `CommerceNode.start` starts the server first, then calls `Dependencies.seedShop`, and only then starts the subscriptions, the logger and the sweeps, since the sales and the search are built before their subscriptions run. Shoppers can reach a node while it seeds, so on a first start the products show up as they're saved.

## Background work

A consumer reads the partitions its node owns. `EventLog.consumer(group, ownership)` gives a node's consumer only the streams it owns, and looks again before every poll, acknowledgement and retry. A stream it has just taken over starts from where the group committed, and one it has lost is forgotten, so the new owner carries on from there.

On Kafka, the consumer is assigned its partitions directly instead of joining its group, since the nodes already share the partitions out through the ownership group. Each node commits only its own partitions' places. An acknowledgement or retry for a stream that moved since its record was polled is ignored, and the new owner reads the record again.

Each subscription, and the logger, uses the node's ownership. So every event is handled on the node that owns its partition, which is where the entities it changes are saved, and every record is logged once.

The Subscriptions view shows every partition's progress. A partition this node handles shows where its consumer has got to, and one that another node handles shows what the group committed.

Only one node sweeps: whichever owns `p0`, and another takes over if it goes. A sweep reads indexes that span every partition and sends each save to its owner. Splitting it by partition would need an index for each, and two nodes sweeping at once would only do the same work twice. Building the sales on a new store also happens there.

The sales are counted there too, every partition of sales' log, rather than each node counting its own. The admin page lists the best seller first, a page at a time, from an index that each sale moves its products along. To move a product, the counter needs the product's total, and no node would know it if each counted only some of the sales. One node can keep up, since sales' log gets a handful of records for each order. Its `product-sales` consumer is given every partition while its node owns `p0`, and none otherwise, so the group carries on from where it got to when `p0` moves. Each write is fenced with the node's claim on `p0`, so a node that lost it without knowing can't write over the new counter's sales. A rebuild asked of another node is sent to the counter, through `/internal/rebuild/product-sales`.

The revenue total keeps up on the other nodes by reading it from the store every 2 seconds, which is one value.

No server clears the topics. One that did when it started would delete them from under the others, so only `reset.sh` resets.

## Running three servers

`./start-cluster.sh` runs three servers on ports 8081 to 8083 on this machine, built once with `installDist`, and an nginx container from `compose.yaml` in front of them on port 8080, so the shop is where it always is. The servers run on the host, not in containers, because the broker tells clients to find it at `localhost:9092`, and a container couldn't reach that without another listener. Each server gets two GC threads, where the JVM would give it one for every core. Three servers on one machine would otherwise have three times as many GC threads as it has cores, all wanting them at once when they collect. That mattered when the machine was short of CPU and a collection took hundreds of milliseconds. Now that collections are short, two threads and eight gave the same times under heavy load, as [Comparing settings](shoppers.md#comparing-settings) shows, so two is a safe choice rather than a faster one. The balancer, in `cluster/nginx.conf`, has room for thousands of connections and keeps its connections to the servers open, since a stress test keeps hundreds of requests open at once and nginx's defaults would close new ones. It refuses `/internal/` from outside, doesn't buffer the event stream, and tries another server when one has stopped. When none of them answers, as in the half minute or so before the servers are listening, it shows `cluster/unavailable.html` with a 503 instead of its own 502. That page reloads every 5 seconds, so the shop turns up by itself once a server does. It only starts with compose's `cluster` profile, so `./start.sh` still runs one server on its own. `COMMERCE_INSTALL` runs an install that's already built instead of building one, and `COMMERCE_NODE_OPTS` adds JVM options to every server, which is how `./bench.sh` compares settings, as [Shoppers](shoppers.md#comparing-settings) explains.

A crash costs a pause, not errors. The ownership group's session is 10 seconds, with a heartbeat every 3, and `ClusterNodes` tries for 20 seconds. So a request for a crashed node's partitions waits for the new owner. In a test with three servers, killing one with `kill -9`, every request still succeeded, the slowest after 12 seconds. With Kafka's default session of 45 seconds, the session would outlast the retries, and those requests would fail. A node that stops cleanly hands its partitions over at once.

Readers ask the broker not to hold a fetch at all. Reading a topic up to its end means asking the broker where the end is, and the broker answers a connection's requests in turn. Kafka's consumer sends its next fetch as a poll returns records, so the poll that reaches the end leaves behind a fetch for records that aren't there yet. The broker would hold that fetch until records came, for up to half a second by default, and the next run's question about the end would wait behind it. A run comes after a save, and a checkout's saves come one after another, so that wait was paid often. With the broker holding fetches for 10ms, a run's read of the topic took 10ms at the p95 on one server with 8 shoppers arriving a second, and about 1.5ms without. That took completing a checkout from 62ms to about 49ms at the median, and from about 110ms to 64ms at the p95, in two alternating rounds on 2026-11-15. Under heavy load on three nodes, a run took a fifth less time and the subscriptions kept up as well as before.

Writers hardly wait either. By default, Kafka's producer holds a record for up to 5ms in case others come along to share its request. A save waits for its record, though, and a checkout makes a dozen saves one after another, so it waited about 60ms for little gain. The producer's `linger.ms` is 1. We measured three settings on 2026-11-15, each run twice, alternating, so that a laptop's drift (#57) would show up as disagreement between the rounds, which `./bench.sh` now does:

| | 5ms, the default | 0 | 1ms |
|---|---|---|---|
| One server, 8 shoppers a second: a save's write at the median | 6 to 7ms | 1ms | 2ms |
| Completing a checkout at the median | 92 to 96ms | 53ms | 62ms |
| Three nodes, `--profile heavy`: completing a checkout at the p95 | 392 to 427ms | 425 to 455ms | 386 to 406ms |
| The subscriptions' largest backlog | 700 to 760 | 900 to 950 | 720 to 770 |

Under heavy load, saves arrive together and share requests whatever the setting, and the three gave the same request times within the noise. Not waiting at all made the subscriptions fall a quarter further behind in both rounds, probably because the broker had more, smaller requests to handle on a machine that's short of CPU *(inferred)*. Waiting 1ms kept most of the gain at light load and none of that cost.

## Tests

The cluster has a lot of moving parts, so it has a lot of tests:

- `EventLogContract`, which both logs pass, checks that a record lands in the stream `streamOf` names, that a read can take only some streams, and that a node can't record in a stream it doesn't own. It checks fencing: what an earlier epoch writes after a claim is left out by `readAll`, consumers and `follow`, a read starting after a claim still leaves it out, a group moves past it, a record written without a claim is never left out, and a change whose claim was overtaken isn't counted as saved. And it checks that a consumer reads only its node's streams, carrying on from the group's place in one it takes over.
- `StoreContract` checks claims, fences and the latest epoch a stream was claimed with, on both stores.
- `KafkaOwnershipTest`, on a real broker, checks that one node owns every partition, that two share them and one leaving hands its on, that a node claims each partition it takes over, that a node whose stream another claims can't save in it and what it writes is left out, and that a node whose claim fails leaves the group and joins again.
- `EventSourcedRepositoryProjectionTest` checks that a node projects only its own streams, that one that lost its stream can't write over the new owner's copy or count its event as saved, and that a node that takes a stream over checks a save against the previous owner's last save.
- `ClusterTest` runs two nodes in one process on shared topics and a shared store, reaching each other without HTTP. A cart the other node owns is saved there and read on both, a version conflict on the owner comes back as the same error, a purchase through one node of products on both completes and sells its stock, and a save sent to a node that has just lost the partition is asked of its new owner. It checks that each kind of new ID lands in its key's partition, that two nodes creating products with the same SKU at once create one, that two nodes starting a checkout of one cart at once hold its stock once, that the node owning `p0` counts every sale and makes a rebuild asked of the other, and that nodes starting again together seed without waiting on each other.
- `HttpNodeTransportTest` checks each answer over HTTP, a node that can't be reached, and a request whose answer doesn't come in time. `RemoteAvroTest` sends one of every error case.
- `StoredProductSalesReportTest` checks that a node owning only another stream counts nothing, and that one whose claim on `p0` is out of date can't write the sales.
- `ClusterOnKafkaTest` runs nodes as `main` starts them, each a whole server from `commerceNode` on a port of its own, sharing one broker and one Redis in containers and reaching each other over HTTP. A purchase through one node of a cart the other owns is paid for and its stock sold by each product's owner, a node that stops hands its partitions to the other, which carries on with its carts, and two nodes selling the last unit at once sell it once. The broker's container comes from `KafkaTestServer` in `commerce-kafka`'s test fixtures.
