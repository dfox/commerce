# Running as a cluster

[← README](../README.md)

Several copies of the server can run against one Kafka and one Redis, and `./start-cluster.sh` runs three behind a balancer. A single server works the same way, as a cluster of one. [#30 in the plan](../PLAN.md#30-several-servers-can-run-with-some-limits) says what's left open.

## Each entity has one owner

Every entity is owned by one node at a time, and only its owner saves it. Ownership follows the broker's partitions rather than a hash of its own:

- **All topics have the same number of partitions**, 12, fixed when the topics are made. A node that owns partition 7 owns partition 7 of every topic, and so every entity whose key lands there. The server refuses to start on topics with any other count, since keys would move if it changed.
- **Kafka hands the partitions out.** Every node joins one consumer group on a coordination topic with 12 partitions, `commerce.ownership`. The partitions it's assigned are the ones it owns, and when a node joins, leaves or dies, the group rebalances within seconds.
- **A log says which stream an event goes to.** `EventLog.streamOf(event)` names the partition, as its positions do, such as `p7`. The Kafka log picks the partition itself, by the same hash as Kafka's default partitioner, and sets it on the record, so the two can't disagree.

Owning whole partitions keeps three things that a single server relies on:

| | Why it needs one writer per partition |
|---|---|
| **Order** | Events with the same key stay in order because only one node writes their partition |
| **The copy in Redis** | Each repository's projection writes one partition's events in order, and the store records how far it has got by stream, which is a partition |
| **Fencing** | A node can be paused, lose its partitions, and carry on when it wakes as if it still owned them. Readers of the log, and Redis, both refuse what it writes then, partition by partition, as below. |

**The version check stays on the owner.** A save checks the aggregate's version against the store while holding its lock in memory, and then appends its event, so a decision made from an out-of-date read gets a conflict, and the services handle it as they would on one server. A node that has just taken a partition over runs its projection before its first save there, since the previous owner may have saved an event without projecting it, and the check would otherwise read an older copy and accept a second event with the same version.

**With one node, it owns every partition.** `SoleOwner` owns everything, and neither claims nor fences, which is how a single server and the tests in memory run.

## Claiming a partition

**A claim gives an epoch.** When the ownership group assigns a node a partition, `KafkaOwnership` claims it in Redis, through `StoreClaims`, which returns an epoch higher than any before. It then writes a claim marker with that epoch to the partition in every topic, and only then counts the partition as owned. `Ownership.owned()` gives each owned stream's epoch, and every write the node makes for the stream uses it: records in the log, the projection's writes to the store, and `StreamOwners`.

**Claims are kept in Redis, so Kafka needs Redis.** Epochs must only go up, and a counter in memory would start again below the claims already in the topics after a restart. A node on Kafka refuses to start without `REDIS_URL`. A node whose claim fails, such as when Redis can't be reached, leaves the group and joins again until it owns its partitions.

## Fencing a node that doesn't know it lost its partitions

Kafka has no way to append only if a condition holds, so it can't refuse a stale owner's write. Instead, the write reaches the topic, and no reader counts it:

- **Each record carries its writer's epoch**, in a Kafka header, so the Avro schemas don't change. A record written by something that never claims a stream, such as a report on the operations topic, has none, and is never fenced off, so writers that don't need fencing don't need claims.
- **Every reader leaves out stale records**, through `StreamEpoch`: in a stream, a record written with an epoch lower than a claim marker's before it isn't delivered, and claim markers never are. That holds in both logs, for `readAll`, consumers and `follow`, and `EventLogContract` holds them to it.
- **Positions carry the epoch in force.** `PartitionOffset` has an epoch, written into its text only when there is one. A projection that starts from the store's position, or a consumer from its group's committed offset, whose metadata holds the epoch, knows which claim it's under without reading the partition from the start. `follow` starts near the end without one, so it can show a fenced record until it reads a claim marker, which is [#29 in the plan](../PLAN.md#29-the-live-event-log-can-show-a-write-that-was-fenced-off).
- **A writer checks its claim after writing.** Once the log has a record, `AggregateLog.record` asks `Ownership.holds`, which reads the partition's latest claim from Redis. If no later claim has been made, any later claim marker comes after the record, so it's kept. If one has, the save fails, though the record may have come before the marker and be kept. Then it's like a confirmation that was lost: the caller sees a failure, a repository marks the aggregate unsure, and a translator doesn't acknowledge its event, so the new owner translates it again. A record is never counted as saved and then left out. That costs one read from Redis per save, rather than reading the topic again.
- **What's never delivered counts as handled.** A consumer commits past claim markers and fenced records, with the epoch in force there, and an acknowledgement may skip records the last poll fenced off. A claim marker counts toward a group's backlog until its next poll.

**Redis refuses a stale write itself.** `StoreChanges.fence(log, stream, epoch)` makes a write refuse to go ahead if the stream has been claimed with a later epoch. Redis checks it with `WATCH` and a transaction. A transaction that has begun always ends: a caller that stops waiting doesn't cancel it, and one that fails part way is discarded, since a connection left inside one would refuse every write after it. Each repository's projection reads and writes only the streams its node owns, fences every write with their epochs, and reads its positions again whenever ownership changes, since another node may have moved a stream on meanwhile.

Neither check uses a timestamp. Epochs come from a counter in Redis, and order comes from the log.

## Saves go to their owner

- **Every repository's `save` goes to the owner.** `EventSourcedRepository.saveAtOwner` saves on this node if it owns the entity's partition, and otherwise sends the event to the owner, whose copy of the same repository saves it with the same version check, and reads its refusal back as the same domain error. So the services don't know there's more than one node.
- **`InventoryRepository.change` takes a `StockChange`**, a sealed class in the domain with one case for each of `InventoryItem`'s decisions, so that a change can be sent to the product's owner and decided there, under its lock. A function couldn't be sent.
- **The payment processor's account is one entity.** Every webhook is keyed by the account, so the account is in one partition, and its owner answers every call that changes it. It stands in for an outside vendor, so that's an acceptable bottleneck. Its lookups are reads, like any other.
- **Which node owns each partition** is kept in the store by `StreamOwners`: each node records its address against every partition it owns, once a second, fenced by its claim. A run that fails, such as one whose fence was refused during a rebalance, is reported as `PeriodicJobFailed` and tried again a second later. Other nodes look an owner up there and keep it, and forget it when the owner turns out to have moved.
- **Requests go over HTTP**, to `/internal/` on the owner, through `HttpNodeTransport`. The owner answers 200 with what came of it, 409 with what it refused, or 421 if it doesn't own the partition. `ClusterNodes` asks again, every 200ms for about 20 seconds, while a partition has no owner recorded, its owner has moved, or its owner can't be reached, which covers a rebalance. Can't be reached means the connection was refused or couldn't be made in time, so the owner never got the request. A request that may have reached it, but whose answer didn't come back, such as one that timed out, fails instead of being sent again, since receiving or removing stock carries no identity that would let the owner refuse it the second time. The caller sees the failure as it would a save whose confirmation was lost. Like `/admin`, `/internal` has no authentication, so only the other nodes may be able to reach it.
- **What goes over the wire is Avro**, in `remote.avdl`. A save sends its event as the event's own record. What a save or a stock change refuses comes back as one record for each error class, which `RemoteAvro` maps exhaustively, so a new error doesn't build until it can be sent.
- **Each node has an address.** `COMMERCE_PORT` sets the port, 8080 unless it's set, and `COMMERCE_ADDRESS` where other nodes reach it, `http://localhost` and the port unless it's set. Nodes only find each other with Kafka and Redis both, since they share the store.

## Reads ask the owner to catch up

A read of another node's partition asks the owner to catch its copy up first, and then reads the shared store, so it sees every event the topic had when it was asked. A list asks every other node. Comparing the copy's position with the topic's end wouldn't do, since claim markers and fenced records take offsets that the copy's position never reaches *(inferred)*.

## Keys kept in one partition

**A new entity's ID is chosen in the same partition as the key it must be checked or looked up by.** One node then saves everything with that key, in order, so the locks and lookups that a single server relies on hold across nodes, with no extra aggregate or topic.

| Kept together | Chosen by | What it makes safe |
|---|---|---|
| Products with the same SKU | `ProductRepository.newId(sku)` | The SKU check, under the second set of locks, sees every product that could have the SKU |
| A cart's checkouts, with the cart | `CheckoutRepository.newId(cartId)` | `OPEN_BY_CART` has one writer, which applies a cart's checkouts in order |
| A holder's reservations | `ReservationRepository.newId(holder)` | The one-open-reservation check, and `LATEST_BY_HOLDER`, are on one node |
| A subscription's dead letters | `DeadLetterRepository.newId(subscription)` | The count of those waiting has one writer |

- **`EventSourcedRepository.idWith(key, random)`** draws random IDs until one lands in the key's stream, which takes about as many tries as there are streams. The repository chooses the ID because only it knows how its topic is partitioned, and services call `newId` rather than `random()`.
- **An order has its checkout's ID**, so an order, its checkout, its reservation and its cart are all in the cart's partition. Only each product's stock and the payment processor's account are elsewhere. Sales' integration events are keyed by order, so a checkout's, order's and sales' records with the same key are in the same partition number too.
- **A return's ID belongs to one order**, so `ORDER_IDS_BY_RETURN` has one writer.
- **Product sales are counted per stream** of sales' log, under keys of their own, and added up when read. A sale and its refunds have the same key, so they're counted in the same stream. Counting writes only its own stream's place in the log, so nodes counting different streams never write the same value.
- **Indexes need nothing.** Each member of a sorted set belongs to one aggregate, so writes from different partitions add and remove different members.
- **Fixtures have no IDs of their own.** Each product is seeded by the owner of its SKU, which gives it an ID there, and a later start's seed is refused as a duplicate SKU. A seeded product that has never had stock, because a start stopped between saving it and receiving its stock, is found by its SKU and given its stock on the next start. A product and its stock have the same key, so they have the same owner. Tests find a seeded product by its SKU.

## Background work

- **A consumer reads the partitions its node owns.** `EventLog.consumer(group, ownership)` gives a node's consumer only the streams it owns, and looks again before every poll, acknowledgement and retry. A stream it has just taken over starts from where the group committed, and one it has lost is forgotten, so the new owner carries on from there. On Kafka, the consumer is assigned its partitions rather than joining its group, since nodes already share the partitions out through the ownership group, and each node commits only its own partitions' places. An acknowledgement or retry for a stream that moved since its record was polled is ignored, and the new owner reads the record again.
- **Each subscription, and the logger, uses the node's ownership**, so every event is handled on the node that owns its partition, which is where the entities it changes are saved, and every record is logged once.
- **The Subscriptions view shows every partition's progress.** A partition this node handles shows where its consumer has got to, and one another node handles shows what the group committed.
- **One node sweeps**: whichever owns `p0`, and another takes over if it goes. A sweep reads indexes that span every partition and sends each save to its owner, so splitting it by partition would need an index for each, and two nodes sweeping at once would only do the same work twice. Building the sales on a new store is done there too.
- **Rebuilding the sales isn't a sweep.** Whichever node is asked rebuilds the partitions it owns, and asks the owners of the others to rebuild theirs, through `/internal/rebuild/product-sales`. Each owner rebuilds under the same lock as it counts, so a sale counted during a rebuild is either read by it or passed over by it, and never written over by another node.
- **The revenue total follows other nodes' sales** by reading the total from the store every 2 seconds, as well as when this node counts a sale.
- **No server clears the topics.** One that did as it started would delete them from under the others, so only `reset.sh` resets.

## Running three servers

- **`./start-cluster.sh` runs three servers** on ports 8081 to 8083 on this machine, built once with `installDist`, and an nginx container from `compose.yaml` in front of them on port 8080, so the shop is where it always is. The servers run on the host rather than in containers because the broker tells clients to find it at `localhost:9092`, which a container couldn't reach without another listener. The balancer, in `cluster/nginx.conf`, refuses `/internal/` from outside, doesn't buffer the event stream, and tries another server when one has stopped. It only starts with compose's `cluster` profile, so `./start.sh` runs one server alone.
- **A crash costs a pause, not errors.** The ownership group's session is 10 seconds, with a heartbeat every 3, and `ClusterNodes` tries for 20 seconds, so a request for a crashed node's partitions waits for the new owner. Running three servers and killing one with `kill -9`, every request succeeded, the slowest after 12 seconds. Kafka's default session of 45 seconds would outlast the tries, so those requests would fail. A node that stops cleanly hands its partitions over at once.
- **Readers ask the broker to hold a fetch only 10ms.** Reading a topic up to its end asks the broker where the end is, and the broker answers a connection's requests in turn, so with Kafka's default the question waits behind a fetch the broker holds for up to half a second until records come. A save takes about 50ms on one server and a read about 25ms.

## Tests

- **`EventLogContract`**, which both logs pass, checks that a record lands in the stream `streamOf` names, that a read can take only some streams, and that a node can't record in a stream it doesn't own. It checks fencing: what an earlier epoch writes after a claim is left out by `readAll`, consumers and `follow`, a read starting after a claim still leaves it out, a group moves past it, a record written without a claim is never left out, and a change whose claim was overtaken isn't counted as saved. And it checks that a consumer reads only its node's streams, carrying on from the group's place in one it takes over.
- **`StoreContract`** checks claims, fences and the latest epoch a stream was claimed with, on both stores.
- **`KafkaOwnershipTest`**, on a real broker, checks that one node owns every partition, that two share them and one leaving hands its on, that a node claims each partition it takes over, that a node whose stream another claims can't save in it and what it writes is left out, and that a node whose claim fails leaves the group and joins again.
- **`EventSourcedRepositoryProjectionTest`** checks that a node projects only its own streams, that one that lost its stream can't write over the new owner's copy or count its event as saved, and that a node that takes a stream over checks a save against the previous owner's last save.
- **`ClusterTest`** runs two nodes in one process on shared topics and a shared store, reaching each other without HTTP. A cart the other node owns is saved there and read on both, a version conflict on the owner comes back as the same error, a purchase through one node of products on both completes and sells its stock, and a save sent to a node that has just lost the partition is asked of its new owner. It checks that each kind of new ID lands in its key's partition, that two nodes creating products with the same SKU at once create one, that two nodes starting a checkout of one cart at once hold its stock once, and that a rebuild through one node is asked of the other for its partition.
- **`HttpNodeTransportTest`** checks each answer over HTTP, a node that can't be reached, and a request whose answer doesn't come in time. **`RemoteAvroTest`** sends one of every error case.
- **`ProductSalesTest`** checks that sales counted apart add up to the same as counted together.
- **`ClusterOnKafkaTest` runs nodes as `main` starts them**, each a whole server from `commerceNode` on a port of its own, sharing one broker and one Redis in containers and reaching each other over HTTP. A purchase through one node of a cart the other owns is paid for and its stock sold by each product's owner, a node that stops hands its partitions to the other, which carries on with its carts, and two nodes selling the last unit at once sell it once. The broker's container comes from `KafkaTestServer` in `commerce-kafka`'s test fixtures.
