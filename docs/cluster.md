# Running as a cluster

[← README](../README.md)

One server is easy to reason about. Every save goes through one process, so a lock in memory is enough to keep two requests from clashing. The moment you run a second copy, that's no longer true, and most of what follows is about how the application gets that guarantee back without a lock: by leaving it to Kafka.

Several copies of the server can run against one Kafka, one OpenSearch and one SeaweedFS, and `./start-cluster.sh` runs three of them behind a balancer. A single server works exactly the same way, as a cluster of one. [#30 in the plan](../PLAN.md#30-several-servers-can-run-with-some-limits) lists what's still open.

## What a partition is

A topic isn't one long list of records. Kafka splits each topic into partitions, and each partition is a list of its own that only ever grows at the end. A record's place in its partition is its offset.

Which partition a record goes to depends on its key. Each topic's key is set in `TopicSpecs`: a domain event's key is its aggregate's ID, an integration event has a key of its own, such as its order's ID, and an operation's key is the service that reported it. The log hashes the key and takes the remainder after dividing by the number of partitions. So every event with the same key lands in the same partition, every time.

That's where order comes from. A partition keeps its records in the order they were written, but there's no order between partitions. Say a shopper adds a lamp to their cart and then changes the quantity to two. Both events have the cart's ID as their key, so they're in one partition, in that order, and everyone who reads the topic sees them that way. Another shopper's cart may well be in a different partition, and a reader can see its events before or after the first cart's. That's fine, since nothing depends on the order of two different carts.

Partitions are also how the work is shared out. A consumer group gives each partition to one of its members, so 12 partitions can be split among as many as 12 readers, each working through its share in order. That's why the number of partitions is also the most nodes that can share the work.

The number can't change once the topics are made. A key's hash stays the same, but the remainder changes with the count. With 13 partitions, most keys would land somewhere new, and a cart's old events would sit in one partition while its new ones went to another.

The code mostly says stream rather than partition. `EventLog` is meant to work on any broker, and a stream is the part of a log that keeps its records in order, which on Kafka is a partition. A stream is named after its partition's number, such as `p7`, and a position such as `p7@12` is offset 12 in partition 7.

Every topic has the same number of partitions and hashes keys the same way, so a partition's number means the same set of keys in every topic. The server refuses to start on topics with any other count.

## Any node saves anything

Say two shoppers add the last lamp to their carts at the same moment, on two different nodes. Something has to decide which of them gets it, and it can't be a lock in either node's memory.

Kafka Streams decides. Every node runs the same topology, and Streams shares its tasks out between the nodes, a task for each partition of the commands topics, as a consumer group shares out partitions. A save on any node is sent as a command to the partition its aggregate's key goes to, and the one task that owns that partition handles its commands one at a time, against the aggregate in its store. So the two holds on the lamp are two commands to the lamp's partition, and the task lets the first through and refuses the second, wherever they came from. [Processes](processes.md#how-a-save-works) walks through a save.

Nothing is sent to another node. There's no owner to find, since a node sends its command to the partition and leaves the rest to Kafka, and waits for the reply, which every node reads. Reads are local too: every node keeps a copy of every aggregate, read from its state topic into a global table.

A node that has lost a task can't save through it. Say a node pauses for a long garbage collection, and while it's frozen, the group decides it's dead and gives its tasks to another node. When it wakes up, it may be part way through a command. But Streams writes a task's results in a transaction, with the task's place among the commands, and the broker fences off the transaction of a producer that has been replaced. So the stale node's results never become visible, and the new owner handles the command again from the task's last committed place.

A node's tasks move when it stops. `StreamsAggregates` leaves the group as it closes, so another node takes its tasks over at once. A node that dies loses them once its session runs out, after 10 seconds. A save sent in the meantime waits for its reply, for up to 30 seconds, so it comes back once the new owner has rebuilt the task's store from its changelog.

## Keys kept in one partition

Some checks span more than one entity. Two products can't share a SKU, for example, and a holder can only have one open reservation. On one server, a lock handles that. Across nodes, the trick is to make sure everything such a check needs is in the same partition. So a new entity's ID is chosen to [land in the same partition](#what-a-partition-is) as the key it must be checked or looked up by. One task then sees everything with that key, in order, and checks it in its own store.

| Kept together | Chosen by | What it makes safe |
|---|---|---|
| Products with the same SKU | `ProductRepository.newId(sku)` | The task keeps every SKU it has given out, so a second product with one is refused |
| A cart's checkouts, with the cart | `CheckoutRepository.newId(cartId)` | One task applies a cart's checkouts in order, so the cart's open checkout is always the latest |
| A holder's reservations | `ReservationRepository.newId(holder)` | The task notes each holder's latest reservation, so a second open one is refused |
| A payment's authorizations, captures and refunds | `FakeProcessorRules`, which makes an authorization's ID with its reference and a capture's with its authorization | One task answers every call about a payment, so a capture never comes before what it captured |
| A subscription's dead letters | `DeadLetterRepository.newId(subscription)` | The task counts those waiting |

`StreamsAggregates.idWith(key, random)` draws random IDs until one lands in the key's partition, which takes about as many tries as there are partitions. The repository chooses the ID because only it knows how its topic is partitioned, so services call `newId` and not `random()`.

An order has its checkout's ID, so an order, its checkout, its reservation and its cart all end up in the cart's partition. Only each product's stock lives elsewhere. A payment's webhooks are keyed by its checkout's ID, or by an ID made in the same partition, so they share the cart's partition number too.

## Seeding

Fixtures have no IDs of their own. Each product is given an ID with its SKU, and a later start's seed is refused as a duplicate SKU. If a start stopped between saving a product and receiving its stock, the product has never had stock, so the next seed finds it by its SKU and gives it its stock.

The node that sweeps, which the next section explains, seeds with the `Seeder` in `commerce-seed`, and so does a node that takes the sweeping over. Say three nodes start together for the first time, and the one seeding is stopped half way through the catalog. The node that takes over finds it hasn't seeded since it became the sweeper, so it seeds, as a periodic job checks every few seconds, and everything the first saved is passed over. A node that stops sweeping part way stops seeding.

For a moment, two nodes can both be seeding, such as when the old sweeper hasn't yet heard it has lost the sweeping. That's safe, because a product's first stock is the stock command `ReceiveFirst`, which receives it only if the product has never had stock. The product's task runs its commands one at a time, so of two seeds that both send it, the second does nothing. The other nodes read what's seeded from their own copy of every aggregate, and shoppers can reach any node while it seeds, so on a first start the products show up as they're saved. `CommerceNode.start` starts the server, seeds, and only then starts the subscriptions, the logger and the sweeps, since the search is built before its subscription runs.

A node's server answers within a second of starting, but its Kafka Streams and sales report take a while longer, about 15 seconds when the whole cluster starts at once. A request answered meanwhile would fail part way, such as an admin reading the sales before they're being counted. So until both run, the node answers every request with 503 and `Retry-After: 5`. The balancer tries a read on another node, and a client, such as the shoppers' script, waits and asks again.

When every node is starting, the balancer has no node left to try, so it passes on the last one's answer. If that answer were empty, someone opening the shop would see a blank page, and nothing would reload it. So a request that names HTML in its `Accept` header, as a browser's request for a page does, gets the same page the balancer shows before any node answers, which reloads itself every 5 seconds. The build copies `cluster/unavailable.html` into the server, so there's one page. The shop's own requests, and the shoppers', accept any type without naming HTML, so they still get an empty 503. A single server from `./start.sh` works the same way, with no balancer in front.

## Background work

Each subscription, and the logger, is a consumer group, and every node's consumer is a member. Kafka shares each topic's partitions out between the members, so every event is handled by one node, and every record is logged once. A partition a node is given starts from where the group committed, and one it loses is forgotten, since every acknowledgement is committed as it's made. A node that crashes keeps its partitions until its session runs out, after 10 seconds, where Kafka's default is 45.

Each node reports its own consumers' lag in each partition it has, so Grafana's dashboard, which reads every node's, shows every partition, whichever node handles it. See [Telemetry](telemetry.md).

Only one node sweeps. The nodes join a consumer group on the `sweeper` topic, which has one partition, so Kafka assigns it to one node, and if that node goes, to another. `KafkaSweeper` follows the group on a thread of its own, and a sweep runs only where it says this node has the partition. A sweep reads lists that span every partition, from the node's own copy, and two nodes sweeping at once would only do the same work twice.

The sales are counted by Kafka Streams, which shares the counting between the nodes and gives every node a copy of the report, as [Events](events.md) explains.

No server clears the topics. One that did when it started would delete them from under the others, so only `reset.sh` resets.

## Running three servers

`./start-cluster.sh` runs three servers on ports 8081 to 8083 on this machine, built once with `installDist`, and an nginx container from `compose.yaml` in front of them on port 8080, so the shop is where it always is. The servers run on the host, not in containers, because the broker tells clients to find it at `localhost:9092`, and a container couldn't reach that without another listener. Each server gets two GC threads, where the JVM would give it one for every core. Three servers on one machine would otherwise have three times as many GC threads as it has cores, all wanting them at once when they collect. That mattered when the machine was short of CPU and a collection took hundreds of milliseconds. Now that collections are short, two threads and eight gave the same times under heavy load, as [Comparing settings](shoppers.md#comparing-settings) shows, so two is a safe choice rather than a faster one. The balancer, in `cluster/nginx.conf`, has room for thousands of connections and keeps its connections to the servers open, since a stress test keeps hundreds of requests open at once and nginx's defaults would close new ones. It doesn't buffer the event stream, and tries another server when one has stopped, or for a read when one answers 503 because it's still starting. It never sends a POST again, since a 503 for one could be a payment that a server refused as unavailable. When none of them answers, as in the half minute or so before the servers are listening, it shows `cluster/unavailable.html` with a 503 instead of its own 502, the page the servers show a browser while they start. That page reloads every 5 seconds, so the shop turns up by itself once a server does. It only starts with compose's `cluster` profile, so `./start.sh` still runs one server on its own. `COMMERCE_INSTALL` runs an install that's already built instead of building one, and `COMMERCE_NODE_OPTS` adds JVM options to every server, which is how `./bench.sh` compares settings, as [Shoppers](shoppers.md#comparing-settings) explains.

A crash costs a pause, not errors *(inferred)*. A crashed node's tasks and partitions move once its sessions run out, after 10 seconds, and a save waits up to 30 seconds for its reply, so a save to one of its partitions waits for the new owner rather than failing.

The log's producer waits at most 1 millisecond to batch a record with others, where Kafka's default is 5, since a caller that publishes waits for its record.

## Tests

The cluster has a lot of moving parts, so it has a lot of tests:

- `EventLogContract`, which the Kafka log passes, checks that a record lands in the stream `streamOf` names, that a read can take only some streams, and that a consumer made again carries on from its group's place. `KafkaEventLogTest` adds that two nodes in one group handle every record once between them, and that a node asking for a group again gets the same member.
- Each Streams repository's test runs `StreamsAggregates` on a real broker, and some run two nodes: two creating products with the same SKU at once create one, two requests that begin paying for one checkout let one through, and changes to one product's stock from two nodes at once are each run in turn.
- `ClusterOnKafkaTest`, in `commerce-app`'s integrated suite, runs nodes as `main` starts them, each a whole server from `commerceNode` on a port of its own, sharing one broker in a container. A purchase through one node of a cart and stock on both is paid for and its stock sold, a node that stops hands its tasks and partitions to the other, which carries on with its carts, and both nodes count a purchase in the sales report. Two nodes selling the last unit at once sell it once, which `StreamsInventoryRepositoryTest` shows in `commerce-kafka`, since a product's stock changes are run in turn whichever node sends them. The broker's container comes from `KafkaTestServer` in `commerce-kafka`'s test fixtures.
