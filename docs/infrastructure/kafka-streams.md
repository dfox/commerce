# Kafka Streams

[← README](../../README.md)

Using a broker as an event store has two well-known problems. The first is that a topic can't refuse a write that conflicts, so two requests that change one cart at once would both be written. The second is that loading one aggregate would mean reading a whole partition. The design gets around both with a single writer for each aggregate, which checks every change against it, and a copy of every aggregate's current state on every node. Kafka Streams provides both. It does for the application what it would otherwise do by hand: keeping a copy of a topic, remembering how far it got, letting one change at a time through for each aggregate, and fencing off a node that has lost its partitions.

This document builds on [Kafka](kafka.md), which explains partitions and consumer groups.

## How a save works

A save is the event the service proposes, and the repository answers with the domain's own errors. `StreamsAttributeRepository`, for example, sends the event as a command to the `attributes-commands` topic, keyed by the attribute's ID, and waits. In `AggregatesTopology`, the task that owns that partition checks it against the attribute in its store: a creation for an attribute that exists is `AttributeAlreadyExists`, a change to one that doesn't is `AttributeNotFound`, and a change that doesn't follow on from its version is `AttributeVersionConflict`. A task handles its partition's commands one at a time, so that's all the locking a save needs.

An accepted command is written to the `attributes` topic, which is the record of truth, with the attribute after it to `attributes-state` and a reply to the `replies` topic. Streams commits those, the task's store and its place among the commands in one transaction. So a save is never half made, and a node that has lost the partition can't save to it, because Streams fences off its transaction.

Every node reads `attributes-state` into a global table, so any node answers a read, or a page of the list, from its own copy. The list is a set of keys in that table, written so they sort oldest first, as `StateKeys` lays them out. Every node also reads the replies, and hands each to whichever of its saves is waiting for it. Every save on the node depends on that loop, so it carries on past a poll that fails, and a reply it can't read fails only the save it was for. A save then waits until its own node's copy shows the change, so a read straight after it sees it. A save that conflicts waits too, until its node's copy shows the version it conflicted with. A checkout that two finishers complete at once is why: the one that loses reads the checkout to see that the other completed it, and it mustn't find it still being paid for.

Every aggregate is an `AggregateSpec`, or a `CommandSpec` where the task runs the command itself, and `StreamsAggregates` builds one topology from all of them before it starts. Each one's state is written as Avro, as [Kafka](kafka.md#avro) explains.

## What each aggregate asks of its task

Attributes need nothing more than that. The others each show something else a task can do.

Products show what else an aggregate can ask of its task. A SKU must be unique, which no one product could check. But `newId` makes each product's ID go to its SKU's partition, so the one task that handles that partition's commands sees every product with that SKU, and keeps the SKUs it has given out in its store. A second product with a SKU that's taken is refused with `DuplicateSku`, even when two nodes try at once, with no lock. And since every cart read shows each product as it was when it was added, a product keeps its history: every event and every version goes to `products-state` too, so `findVersion` and the admin's history read them from the node's own copy.

Carts show two more. An expired cart is removed rather than changed, so `CartSpec` says which event removes it, and its task takes the cart, its place in the list and its events out of the state topic, keeping only that its ID was used, so a new cart can't take it. A shopper who leaves is removed the same way. A creation that names a removed ID is answered `Removed` rather than `AlreadyExists`, so the shoppers' repository can say the shopper left, while the others treat it as taken. And carts are where a bug would hurt most, so an event the aggregate refuses, which only a bug could propose, is replied to as refused, and the save fails with that bug. It isn't thrown inside the topology, since that would stop every aggregate's saves with it.

Checkouts and orders tell other contexts in the same breath. Each has a `Publication`, which gives the integration event for an event, and the task writes it to `sales` in the same transaction as the event, the aggregate's state and the reply. Readers read only what a committed transaction wrote, so an integration event is published exactly once, and only for an event that was saved, as [Telling other contexts](../design/processes.md#telling-other-contexts) explains. A checkout's version check is what lets only one request begin paying for it: two requests that both try are two commands at the same version, and the task accepts the first.

Stock and reservations need something different. Many checkouts change one product's stock at once, and none of them should fail just because another got there first, so stock doesn't take events at a version. `StockSpec.commands` is a `CommandSpec`: a save sends the `StockChange` itself, and the task runs it on the product's stock as its store holds it, with `Handle` in place of `Decide`. A product's changes take turns in its task, so each hold is checked against the stock the one before it left, and a refusal such as `InsufficientStock` comes back in the reply as the domain's own error. A reservation is saved as an event, but its holder may have only one open at a time, which no one reservation could check. So `newId` puts a holder's reservations in one partition, as a product's ID goes with its SKU, and the task keeps a note of each holder's latest reservation in its store. `refusalOf` reads the note and refuses a new reservation with `ActiveReservationExists` while the last one is open. A restock that a product took back is a note in its task in the same way, so the same restock can't come back twice. A finished restock is only ever created, so a second one is refused as one that exists.

Refunds and dead letters need nothing new, apart from one count. The Dead letters view, and the dashboard, show how many are waiting from each subscription, and shouldn't read them all to say so. A subscription's dead letters share a partition, since `newId` makes their IDs to, so the task keeps the count, as `countsOf` tells it to, and writes each change of it to the state topic, where every node reads it.

The fake payment processor isn't an aggregate, so it has a part of the topology to itself. Its rules, in `FakeProcessorRules` in `commerce-fakepayments`, decide each call from what's recorded about its payment, which they read through `PaymentRecords`. `StreamsPaymentProcessor` sends each call to its payment's partition, and the task that owns it runs the rules on the records in its store, sends the webhook to `payment-webhooks`, and answers, all in one transaction. A call repeated with the same idempotency key gets the first one's answer, as a vendor's would.

Nothing is kept in memory that grows with the business. Lists are places in the state topic, keyed as `StateKeys` says, and counts are `countsOf`.

## Any node saves anything

Say two shoppers add the last lamp to their carts at the same moment, on two different nodes. Something has to decide which of them gets it, and it can't be a lock in either node's memory.

Kafka Streams decides. Every node runs the same topology, and Streams shares its tasks out between the nodes, a task for each partition of the commands topics, as a consumer group shares out partitions. A save on any node is sent as a command to the partition its aggregate's key goes to, and the one task that owns that partition handles its commands one at a time, against the aggregate in its store. So the two holds on the lamp are two commands to the lamp's partition, and the task lets the first through and refuses the second, wherever they came from.

Nothing is sent to another node. There's no owner to find, since a node sends its command to the partition and leaves the rest to Kafka, and waits for the reply, which every node reads. Reads are local too: every node keeps a copy of every aggregate, read from its state topic into a global table.

A node that has lost a task can't save through it. Say a node pauses for a long garbage collection, and while it's frozen, the group decides it's dead and gives its tasks to another node. When it wakes up, it may be part way through a command. But Streams writes a task's results in a transaction, with the task's place among the commands, and the broker fences off the transaction of a producer that has been replaced. So the stale node's results never become visible, and the new owner handles the command again from the task's last committed place.

A node's tasks move when it stops. `StreamsAggregates` leaves the group as it closes, which Streams doesn't do by default, so another node takes its tasks over at once. A node that dies loses them once its session runs out, after 10 seconds. A save sent in the meantime waits for its reply, for up to 30 seconds, so it comes back once the new owner has rebuilt the task's store from its changelog. One that waits longer fails with an `IllegalStateException`, as any failure of the server does, so a subscription retries its record. It isn't a cancellation, which is how Kotlin's own timeout ends, since every loop takes a cancellation as being told to stop and would end for good.

Everything survives a restart. Kafka Streams rebuilds each node's stores and copies from their changelogs and state topics, and the sales report its counts.

## Keys kept in one partition

Some checks span more than one entity. Two products can't share a SKU, for example, and a holder can only have one open reservation. On one server, a lock handles that. Across nodes, the trick is to make sure everything such a check needs is in the same partition. So a new entity's ID is chosen to [land in the same partition](kafka.md#partitions) as the key it must be checked or looked up by. One task then sees everything with that key, in order, and checks it in its own store.

| Kept together | Chosen by | What it makes safe |
|---|---|---|
| Products with the same SKU | `ProductRepository.newId(sku)` | The task keeps every SKU it has given out, so a second product with one is refused |
| A cart's checkouts, with the cart | `CheckoutRepository.newId(cartId)` | One task applies a cart's checkouts in order, so the cart's open checkout is always the latest |
| A holder's reservations | `ReservationRepository.newId(holder)` | The task notes each holder's latest reservation, so a second open one is refused |
| A payment's authorizations, captures and refunds | `FakeProcessorRules`, which makes an authorization's ID with its reference and a capture's with its authorization | One task answers every call about a payment, so a capture never comes before what it captured |
| A subscription's dead letters | `DeadLetterRepository.newId(subscription)` | The task counts those waiting |

`StreamsAggregates.idWith(key, random)` draws random IDs until one lands in the key's partition, which takes about as many tries as there are partitions. The repository chooses the ID because only it knows how its topic is partitioned, so services call `newId` and not `random()`.

An order has its checkout's ID, so an order, its checkout, its reservation and its cart all end up in the cart's partition. Only each product's stock lives elsewhere. A payment's webhooks are keyed by its checkout's ID, or by an ID made in the same partition, so they share the cart's partition number too.

## The cost

The cost is the wait. A save goes through a topic, a task and a transaction before it's answered, so the topology commits every 10 milliseconds, where Streams would otherwise wait 100. A reservation's holds on several products are sent at once for the same reason, so a checkout of three products waits for one round trip where it would wait for three, as [Reservations are a process across products](../design/domain.md#reservations-are-a-process-across-products) explains.

`StreamsAggregates` runs it all on each node, starting before the node seeds, since seeding saves attributes. Until it runs, the node answers 503, as [Running as a cluster](../operating/cluster.md#seeding) explains.

## The sales report

The [sales report](../design/events.md#sales-a-read-model-that-can-be-rebuilt) is a topology of its own, `ProductSalesTopology`, run by `StreamsProductSalesReport`. It counts each sale once because Streams commits a task's place in its input, its stores and what it writes in one transaction. So a sale is never counted twice, even when a node stops part way through counting it.

Each partition of sales' log goes through `Admit`, which leaves out what changes no sales, and then through a topic of one partition, so that one task, `Count`, counts every sale, since the totals and the order of the best sellers span them all. `Count` keeps each product's line and the totals in Streams' own stores, which Kafka backs up in topics of their own, and writes each change to a compacted report topic. Every node reads that topic into a `GlobalKTable`, so any node answers a read from its own copy. A `ProductSales` only holds the products that the event being counted changes, so counting a sale reads a few lines, however big the catalog.

The report is keyed so that a range read gives the best sellers in order: each product's place is its units sold and its ID, written so they sort the best first, and counting a sale moves the product along.

A rebuild is a new generation. `rebuild` starts the topology again under a new application ID, beside the one being read, so reads carry on while it runs, and waits until its report has counted the last record each partition held when it began. Sales are written in transactions too, so a partition's last offset is usually a marker rather than a record, and `rebuild` finds the last record by reading back from the end with a reader that only sees what was committed. That's what `Count`'s positions in the report are for: every record goes on to `Count`, with its value only if it counts, so the position moves on past what changes nothing. Offsets alone couldn't say, since the topic between the two steps is written in transactions, and each transaction's marker takes an offset of its own. Then the new report is marked ready, this node reads it, and the generation goes in a topic that every node follows, moving once its own copy is ready. A rebuild that fails stops the generation it started, so trying again can take over its state directory, and a node that fails to follow tries again on its next turn rather than staying on the old generation. The topics of the generation it replaced are left for `reset.sh`, which is [#71 in the plan](../../PLAN.md#71-a-rebuilt-streams-sales-report-leaves-its-old-generations-topics).

There's a cost to running it. Each node keeps the stores of the tasks it runs on disk, under a directory of its own, and a node that takes a task over rebuilds its stores from their topics before it counts again. A brand new generation reads the whole of sales' log before it's ready.

## Tests

Each Streams repository's test runs `StreamsAggregates` on a real broker, and some run two nodes: two creating products with the same SKU at once create one, two requests that begin paying for one checkout let one through, and changes to one product's stock from two nodes at once are each run in turn. The service tests run the same topology in-process, as [Build and test](../operating/build-and-test.md#tests) explains.

`ProductSalesTopologyTest` runs the sales topology without a broker, with `TopologyTestDriver`, and `StreamsProductSalesReportTest` runs the report on a real one, including a rebuild that a second node moves to. The service tests read the same topology in-process, through `DrivenProductSalesReport`, which takes in sales' log before each read. `ClusterOnKafkaTest`, in the integrated suite, runs whole nodes on one broker, as [Running as a cluster](../operating/cluster.md#tests) describes.
