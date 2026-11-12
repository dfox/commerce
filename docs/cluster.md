    # Running as a cluster

[← README](../README.md)

This is the plan for running several copies of the server, and how far it has got. Each phase leaves the build passing and a single server working as it did before, so the work can stop after any phase. Every phase is done, and `./start-cluster.sh` runs three servers behind a balancer. [Known gap 30](../README.md#choreography) says what's left open.

## The idea: each entity has one owner

Every entity is owned by one node at a time, and only its owner saves it. Ownership follows the broker's partitions rather than a hash of its own:

- **All topics have the same number of partitions**, 12, fixed when the topics are made. A node that owns partition 7 owns partition 7 of every topic, and so every entity whose key lands there.
- **Kafka hands the partitions out.** Every node joins one consumer group on a coordination topic with 12 partitions, `commerce.ownership`. The partitions it's assigned are the ones it owns, and when a node joins, leaves or dies, the group rebalances within seconds.

Owning whole partitions keeps three things that the single server relies on:

| | Why it needs one writer per partition |
|---|---|
| **Order** | Events with the same key stay in order because only one node writes their partition |
| **The copy in Redis** | Each repository's projection writes one partition's events in order, and the store already records how far it has got by stream, which is a partition |
| **Fencing** | A node can be paused, lose its partitions, and carry on when it wakes as if it still owned them. Kafka and Redis both refuse what it writes then, partition by partition, as below. |

**The version check stays where it is.** A save already checks the aggregate's version against the store while holding its lock in memory, and then appends its event. On its owner, that's still true, so a decision made from an out-of-date read gets the conflict it gets today, and the services keep their conflict handling. A node that has just taken a partition over runs its projection before its first save there, since the previous owner may have saved an event without projecting it, and the check would otherwise read an older copy.

**With one node, it owns every partition**, so a single server and the tests in memory work as they do now.

## Fencing a node that doesn't know it lost its partitions

| | How a stale owner is refused |
|---|---|
| **The claim** | When a node takes a partition over, it claims it in Redis, through `StoreClaims`, which gives it an **epoch** higher than any before, and only then owns it. |
| **Kafka** | Kafka can't refuse a write, so the log fences instead. Before it owns the partition, the new owner writes a claim marker with its epoch to that partition of every topic, and each record it writes carries its epoch in a header. Every reader leaves out a record written with an earlier epoch after a claim marker, so a stale owner's write is in the topic but never read. A writer checks its partition's latest claim in Redis once the broker has its record, and fails the save if another node has claimed it since, so it never counts a fenced write as saved. See [Saving without log transactions](without-transactions.md#phase-2-fencing-in-the-log-done). |
| **Redis** | Every projection write carries the epoch of each partition it covers, and the store refuses the write, atomically, if a later epoch has claimed one of them. |

## What changes

| Per node today | What goes wrong with two nodes | The change | Phase |
|---|---|---|---|
| Each aggregate's lock and version check | Two nodes pass the same check and both publish | Only the owner saves. Other nodes send it the save. | 1, 2 |
| The projection writing every partition into Redis | Two nodes apply the same events, and values that add up are counted twice | Each node projects only the partitions it owns, fenced by epoch | 1 |
| The transactional ID `commerce.writer` | A second node fences off the first one's transactions | One transactional ID for each partition | 1 |
| `InventoryRepository.change(productId) { … }`, a decision made under the product's lock | A function can't be sent to another node | The change becomes data, a `StockChange`, that the owner applies under its lock | 2 |
| Reads catching up by running the projection | A node doesn't project another's partitions | A read of another node's partition asks that node to catch its copy up first | 2 |
| The second set of locks that keep SKUs and reservation holders unique | Two nodes can each take the same SKU | A new product's ID is chosen in its SKU's partition, and a new reservation's in its holder's, so one node holds every lock that matters | 3 |
| Lookups keyed by something other than their aggregate: `OPEN_BY_CART`, `LATEST_BY_HOLDER` | Projections of two partitions can overwrite one in either order | A cart's checkouts are kept in the cart's partition, and a holder's reservations in the holder's, so one node writes each lookup, in order | 3 |
| Values added up across partitions: product sales, dead-letter counts | Two partitions' projections both read, add and write | Product sales are kept per partition and summed when read, and a subscription's dead letters are kept in its partition | 3 |
| Subscriptions and the logger, which are assigned every partition | Every node handles every event | A consumer is assigned the partitions its node owns, so each partition's events are handled and logged on one node | 4 |
| The sweeps: snapshots, expiry, recovery | Each runs on every node | One node sweeps: whichever owns `p0` | 4 |
| Seeding, and `COMMERCE_KAFKA_RESET` | Every node seeds, and a reset deletes the others' topics | Each owner seeds its own entities, and only `reset.sh` resets | 4 |

The fake payment processor is one entity with one key, so it stays on one node. It stands in for an outside vendor, so that's an acceptable bottleneck.

## Phases

| Phase | What it does | Status |
|---|---|---|
| **1. Ownership and fencing** | 12 partitions on every topic, the ownership group, every save in a transaction under its partition's ID, epochs in the store, and the projection limited to owned partitions. A save to a partition the node doesn't own is refused. | Done |
| **2. Saves go to their owner** | A node-to-node call for saves, a record in Redis of which node owns which partition at what address, `StockChange`, and reads waiting for the owner's copy | Done |
| **3. Keys that cross partitions** | IDs chosen so that what must be checked or looked up together is in one partition, and product sales kept per partition | Done |
| **4. Background work** | Subscriptions and the logger by partition, the sweeps on one node, and reset only by `reset.sh`. Seeding by owner came early, in phase 2, since nodes starting together would otherwise wait for each other. | Done |
| **5. Proving it** | Tests with several nodes on one broker and one Redis: a node dying part way through a checkout, a stale owner refused, two nodes racing for the last unit or one SKU, partitions moving during a save. A `compose.yaml` with three nodes behind a load balancer. | Done |

## Phase 1 in detail

- **A log says which stream an event goes to.** `EventLog.streamOf(event)` names the partition, as its positions do, such as `p7`. The Kafka log picks the partition itself, by the same hash as Kafka's default partitioner, and sets it on the record, so the two can't disagree.
- **`Ownership`** says which streams this node owns, with a number for each that changes every time it's taken over. `SoleOwner` owns everything, which is how one node in memory runs. On Kafka, `KafkaTopics.ownership` is the node's membership of the ownership group, and opening the topics waits for its first assignment.
- **`AggregateLog.record`** refuses an event for a stream the node doesn't own, which phase 2 will send to its owner instead, and always records through a transaction. `KafkaTransactions` keeps a producer for each owned partition, started as soon as the partition is assigned, which is what fences the previous owner.
- **The store fences writes.** `Store.claim(log, stream)` returns a new epoch for a log's stream, and `StoreChanges.fence(log, stream, epoch)` makes a write refuse to go ahead if it has been claimed with a later one. Redis checks it with `WATCH` and a transaction. A transaction that has begun always ends: a caller that stops waiting doesn't cancel it, and one that fails part way is discarded, since a connection left inside one would refuse every write after it. Claims are by log as well as stream, since each log is projected by one repository, and positions are kept the same way, so one repository's claim never refuses another's writes.
- **`EventSourcedRepository` projects only owned streams.** It claims each one the first time it writes it after taking it over, fences every write with that epoch, writes positions only for the streams it owns, and reads its positions again whenever ownership changes. One node in memory owns everything through `SoleOwner`, so it neither claims nor fences.
- **The topics must have 12 partitions.** Topics made before this have 2, and keys would move if the count changed, so the server refuses to start on them. Run `./reset.sh` to start afresh.
- **Tests:** `EventLogContract` checks that a record lands in the stream `streamOf` names, that a read can take only some streams, that every change is a transaction on its aggregate's stream, and that a node can't record in a stream it doesn't own. `StoreContract` checks claims and fences on both stores. On a real broker, `KafkaOwnershipTest` checks that one node owns every partition, that two share them and one leaving hands its on, that a node whose stream was taken over can no longer save in it, and that a node whose claim fails, as when Redis is unreachable, leaves the group and joins again until it owns its partitions. `EventSourcedRepositoryProjectionTest` checks that a node projects only its own streams, and that one that lost its stream can't write over the new owner's copy.

## Phase 2 in detail

- **Which node owns each partition** is kept in the store by `StreamOwners`: each node records its address against every partition it takes over, once a second, fenced by a claim as any write for a partition it owns is. A run that fails, such as one whose fence was refused during a rebalance, is reported as `PeriodicJobFailed` and tried again a second later. Other nodes look an owner up there and keep it, and forget it when the owner turns out to have moved.
- **Requests go over HTTP**, to `/internal/` on the owner, through `HttpNodeTransport`. The owner answers 200 with what came of it, 409 with what it refused, or 421 if it doesn't own the partition. `ClusterNodes` asks again, every 200ms for about 20 seconds, while a partition has no owner recorded, its owner has moved, or its owner can't be reached, which covers a rebalance. Can't be reached means the connection was refused or couldn't be made in time, so the owner never got the request. A request that may have reached it, but whose answer didn't come back, such as one that timed out, fails instead of being sent again, since receiving or removing stock carries no identity that would let the owner refuse it the second time. The caller sees the failure as it would a save whose confirmation was lost. Like `/admin`, `/internal` has no authentication, so only the other nodes may be able to reach it.
- **What goes over the wire is Avro**, in `remote.avdl`. A save sends its event as the event's own record, so nothing new is written for events. What a save or a stock change refuses comes back as one record for each error class, which `RemoteAvro` maps exhaustively, so a new error doesn't build until it can be sent. `RemoteAvroTest` sends one of every case.
- **Every repository's `save` goes to the owner.** `EventSourcedRepository.saveAtOwner` saves on this node if it owns the entity's partition, and otherwise sends the event to the owner, whose copy of the same repository saves it with the same version check, and reads its refusal back as the same domain error. So the services didn't change.
- **`InventoryRepository.change` takes a `StockChange`**, a sealed class in the domain with one case for each of `InventoryItem`'s decisions, so that a change can be sent to the product's owner and decided there, under its lock.
- **The payment processor's account is one entity.** Every webhook is keyed by the account, so the account is in one partition, and its owner answers every call that changes it. Its lookups are reads, like any other.
- **A read of another node's partition asks the owner to catch its copy up first**, and then reads the shared store. Comparing the copy's position with the topic's end wouldn't do: every save is a transaction, and a transaction's marker takes an offset that the copy's position never reaches, so a copy could never be seen to have caught up.
- **Each node seeds only the fixtures it owns.** A product and its stock have the same key, so they have the same owner.
- **Each node has an address.** `COMMERCE_PORT` sets the port, 8080 unless it's set, and `COMMERCE_ADDRESS` where other nodes reach it, `http://localhost` and the port unless it's set. Nodes only find each other with Kafka and Redis both, since they share the store.
- **Tests:** `ClusterTest` runs two nodes in one process on shared topics and a shared store, reaching each other without HTTP. A cart the other node owns is saved there and read on both, a version conflict on the owner comes back as the same error, a purchase through one node of products on both completes and sells its stock, and a save sent to a node that has just lost the partition is asked of its new owner. `HttpNodeTransportTest` checks each answer over HTTP, a node that can't be reached, and a request whose answer doesn't come in time.

What phase 2 leaves for later: uniqueness and lookups across partitions are still per node, which phase 3 changes, and every node still runs every subscription, sweep and the logger, which phase 4 changes.

## Phase 3 in detail

The plan was a claim entity for each SKU and each reservation holder. A simpler way does the same: **a new entity's ID is chosen in the same partition as the key it must be checked or looked up by.** One node then saves everything with that key, in order, so the locks and lookups that a single server relied on are right again, with no new aggregate or topic.

| Kept together | Chosen by | What it makes safe |
|---|---|---|
| Products with the same SKU | `ProductRepository.newId(sku)` | The SKU check, under the second set of locks, sees every product that could have the SKU |
| A cart's checkouts, with the cart | `CheckoutRepository.newId(cartId)` | `OPEN_BY_CART` has one writer, which applies a cart's checkouts in order |
| A holder's reservations | `ReservationRepository.newId(holder)` | The one-open-reservation check, and `LATEST_BY_HOLDER`, are on one node |
| A subscription's dead letters | `DeadLetterRepository.newId(subscription)` | The count of those waiting has one writer |

- **`EventSourcedRepository.idWith(key, random)`** draws random IDs until one lands in the key's stream, which takes about as many tries as there are streams. The repository chooses the ID because only it knows how its topic is partitioned, and services call `newId` where they called `random()`.
- **An order has its checkout's ID**, so an order, its checkout, its reservation and its cart are all in the cart's partition. Only each product's stock and the payment processor's account are elsewhere.
- **A return's ID belongs to one order**, so `ORDER_IDS_BY_RETURN` already had one writer.
- **Product sales are counted per stream** of sales' log, under keys of their own, and added up when read. A sale and its refunds have the same key, so they're counted in the same stream. Counting writes only its own stream's place in the log, so nodes counting different streams never write the same value.
- **Fixtures have no IDs of their own.** Each product is seeded by the owner of its SKU, which gives it an ID there, and a later start's seed is refused as a duplicate SKU, as before. A seeded product that has never had stock, because a start stopped between saving it and receiving its stock, is found by its SKU and given its stock on the next start. Tests find a seeded product by its SKU.
- **Indexes needed nothing.** Each member of a sorted set belongs to one aggregate, so writes from different partitions add and remove different members.
- **Tests:** `ClusterTest` checks that each kind of new ID lands in its key's partition, that two nodes creating products with the same SKU at once create one, and that two nodes starting a checkout of one cart at once hold its stock once. With random reservation IDs, the last fails. `ProductSalesTest` checks that sales counted apart add up to the same as counted together.

Topics made before phase 3 have entities with random IDs, which these checks don't cover, so start them afresh with `./reset.sh`.

## Phase 4 in detail

- **A consumer reads the partitions its node owns.** `EventLog.consumer(group, ownership)` gives a node's consumer only the streams it owns, and looks again before every poll, acknowledgement and retry. A stream it has just taken over starts from where the group committed, and one it has lost is forgotten, so the new owner carries on from there. On Kafka, the consumer is still assigned its partitions rather than joining its group, since nodes already share the partitions out through the ownership group, and each node commits only its own partitions' places. An acknowledgement or retry for a stream that moved since its record was polled is ignored, and the new owner reads the record again. `EventLogContract` holds both logs to this.
- **Each subscription, and the logger, uses the node's ownership**, so every event is handled on the node that owns its partition, which is where the entities it changes are saved, and every record is logged once.
- **The Subscriptions view shows every partition's progress.** A partition this node handles shows where its consumer has got to, and one another node handles shows what the group committed.
- **One node sweeps, rather than each sweeping its own partitions** as the plan said. A sweep reads indexes that span every partition and sends each save to its owner, so splitting it by partition would mean an index for each, and two nodes sweeping at once would only do the same work twice. Whichever node owns `p0` sweeps, and another takes over if it goes. Building the sales on a new store is done there too. Rebuilding the sales isn't a sweep: whichever node is asked rebuilds the partitions it owns, and asks the owners of the others to rebuild theirs, through `/internal/rebuild/product-sales`. Each owner rebuilds under the same lock as it counts, so a sale counted during a rebuild is either read by it or passed over by it, and never written over by another node.
- **The revenue total follows other nodes' sales** by reading the total from the store every 2 seconds as well as when this node counts a sale.
- **`COMMERCE_KAFKA_RESET` is gone.** A node that cleared the topics as it started would delete them from under the others, so only `reset.sh` resets.
- **Tests:** `EventLogContract` checks that a consumer reads only its node's streams, and carries on from the group's place in one it takes over. `ClusterTest`'s purchase settles both nodes' subscriptions, since each handles its own partitions. A rebuild through one node is asked of the other for its partition.

## Phase 5 in detail

- **`ClusterOnKafkaTest` runs nodes as `main` starts them**, each a whole server from `commerceNode` on a port of its own, sharing one broker and one Redis in containers and reaching each other over HTTP. A purchase through one node of a cart the other owns is paid for and its stock sold by each product's owner; a node that stops hands its partitions to the other, which carries on with its carts; and two nodes selling the last unit at once sell it once. The broker's container comes from `KafkaTestServer` in `commerce-kafka`'s test fixtures, which its own tests share.
- **The other proofs were already there.** A stale owner refused by Kafka and by Redis is checked by `KafkaOwnershipTest` and `EventSourcedRepositoryProjectionTest`, two nodes racing for one SKU or one cart's stock by `ClusterTest`, a save sent to a node that has just lost its partition by `ClusterTest`, and a webhook finishing a sale after the request that began it stopped by `CheckoutServiceTest`.
- **`./start-cluster.sh` runs three servers** on ports 8081 to 8083 on this machine, built once with `installDist`, and an nginx container from `compose.yaml` in front of them on port 8080, so the shop is where it always is. The servers run on the host rather than in containers because the broker tells clients to find it at `localhost:9092`, which a container couldn't reach without another listener. The balancer, in `cluster/nginx.conf`, refuses `/internal/` from outside, doesn't buffer the event stream, and tries another server when one has stopped. It only starts with compose's `cluster` profile, so `./start.sh` is unchanged.
- **A crash costs a pause, not errors.** Running three servers and killing one with `kill -9` showed that its partitions stayed with it for Kafka's default session of 45 seconds, and every request that needed them failed after `ClusterNodes`' 10 seconds of tries. The ownership group's session is now 10 seconds, with a heartbeat every 3, and `ClusterNodes` tries for 20 seconds, so a request waits for the new owner instead: in the same run, every request succeeded, the slowest after 12 seconds. A node that stops cleanly hands its partitions over at once.
- **Reads no longer wait half a second.** The same run showed every request taking 0.5 to 1 second, on one server as on three. Reading a topic up to its end asks the broker where the end is, and the broker answers a connection's requests in turn, so the question waited behind the fetch the broker was holding for that reader, which it holds for up to half a second until records come. Readers now ask it to hold a fetch only 10ms, and a save takes about 50ms on one server and a read about 25ms.
