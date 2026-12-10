# Kafka

[← README](../../README.md)

The design talks about topics: logs that keep everything, split into streams that each keep their order, and read by groups that each remember how far they've got. None of that says which broker keeps them, and the domain, the services and the handlers never find out. Kafka is the one that does. This document is about the log, the `EventLog` port as `commerce-kafka` implements it. How the aggregates are saved on top of it, and how the sales are counted, is in [Kafka Streams](kafka-streams.md).

## Wiring it up

`KafkaTopics` opens a `KafkaEventLog` for each topic, and `main` hands them to `Dependencies`, along with `StreamsAggregates`, which runs every aggregate, and which `Dependencies` builds each Streams repository and the payment processor on, as in `StreamsCartRepository(aggregates)`, and `StreamsProductSalesReport`. It hands over an `OpenSearchIndex` that the product search keeps products in and an `S3PhotoStore` that keeps photos' files too, since nodes share both. `main` finds the servers from `KAFKA_BOOTSTRAP_SERVERS`, `OPENSEARCH_URL` and `S3_URL`, with `S3_ACCESS_KEY` and `S3_SECRET_KEY`, and refuses to start without them.

Kafka stays inside `commerce-kafka`. `KafkaEventLog` is internal, and the rest of the application only sees the `EventLog`s that `KafkaTopics` holds.

## Partitions

A topic isn't one long list of records. Kafka splits each topic into partitions, and each partition is a list of its own that only ever grows at the end. A record's place in its partition is its offset.

Which partition a record goes to depends on its key. Each topic's key is set in `TopicSpecs`: a domain event's key is its aggregate's ID, an integration event has a key of its own, such as its order's ID, and an operation's key is the service that reported it. The log hashes the key and takes the remainder after dividing by the number of partitions. So every event with the same key lands in the same partition, every time. The log picks each record's partition with the same hash as Kafka's default partitioner, so `streamOf` and where a record lands can't disagree.

That's where order comes from. A partition keeps its records in the order they were written, but there's no order between partitions. Say a shopper adds a lamp to their cart and then changes the quantity to two. Both events have the cart's ID as their key, so they're in one partition, in that order, and everyone who reads the topic sees them that way. Another shopper's cart may well be in a different partition, and a reader can see its events before or after the first cart's. That's fine, since nothing depends on the order of two different carts.

Partitions are also how the work is shared out. A consumer group gives each partition to one of its members, so 12 partitions can be split among as many as 12 readers, each working through its share in order. That's why the number of partitions is also the most nodes that can share the work.

The number can't change once the topics are made. A key's hash stays the same, but the remainder changes with the count. With 13 partitions, most keys would land somewhere new, and a cart's old events would sit in one partition while its new ones went to another.

The code mostly says stream rather than partition. `EventLog` is meant to work on any broker, and a stream is the part of a log that keeps its records in order, which on Kafka is a partition. A stream is named after its partition's number, such as `p7`, and a position such as `p7@12` is offset 12 in partition 7.

Every topic has 12 partitions and hashes keys the same way, so a partition's number means the same set of keys in every topic. [Kafka Streams](kafka-streams.md#keys-kept-in-one-partition) relies on that. The server refuses to start on topics with any other count. Each topic is named with a prefix, such as `commerce.sales`.

## What a topic keeps

The operations topic keeps its records for 7 days, with `retention.ms`, because every refused request adds one. Every other topic keeps its records for good, since the topics are the application's store, and the setting is applied again to a topic that's kept from an earlier run.

Keeping everything means keeping what the copies have thrown away. An expired cart is taken out of every node's copy, but Kafka can't drop one cart's records from a topic. Compaction keeps the latest record for each key, which would leave each cart with only its last event, and a time limit would also drop the first events of carts that are still in use. So the copy stays the size of the carts in use, while the carts topic grows with every cart ever made ([#43](../../PLAN.md#43-an-expired-cart-stays-in-its-topic)).

The topics are kept between starts, since they're where everything is saved. The broker keeps its data in a volume, which outlives `docker compose down`. `./reset.sh` deletes every topic and group under the prefix, Kafka Streams' own included, and the search's index, for a fresh start, and the next start makes the seed data again. The index has to go too. A rebuild only writes products, so an index kept across a reset would still find the products from before it, and the services would leave them out of the list, which would show pages with gaps. A server never resets on its own, since with several nodes one would delete the topics from under the others.

## Publishing

`publish` returns once the broker has the record. Every log shares one idempotent producer, which waits for every replica. It waits at most 1 millisecond to batch a record with others, where Kafka's default is 5, since a caller that publishes waits for its record. `TopicServiceLog` publishes through the same producer, and a report the broker refuses goes to logback, since a lost report shouldn't fail the shopper's request.

Each record also says what work it was written for, in headers beside its type: `commerce.correlation-id`, `commerce.actor` and `commerce.via`, as [Following a request](../design/processes.md#following-a-request) and [Who acted](../design/processes.md#who-acted) explain. `publish` takes them from the caller's coroutine context, and leaves out any it doesn't have. A save through the aggregates sends them on its command, and the task copies them onto everything the command writes, so the event, its state and anything published from it all say the same. Reading a record gives them back on its `LogRecord`.

## Consumer groups

Each subscription, and the logger, is a consumer group, named for the group and the topic, and every node's consumer is a member. Kafka shares each topic's partitions out between the members, so every event is handled by one node, and every record is logged once. A partition a node is given starts from where the group committed, and one it loses is forgotten, since every acknowledgement is committed with `commitSync` as it's made. A node that crashes keeps its partitions until its session runs out, after 10 seconds, where Kafka's default is 45.

A log hands out one consumer for each group, however often it's asked, since a member that stopped polling would hold up the group's rebalances until Kafka gave up on it. Kafka's consumer moves past whatever it returns, so before each poll it seeks back to the group's place. That way a record that wasn't acknowledged comes round again, as the contract requires.

`retryLater` pauses the record's partition, and the consumer seeks back to the record once it's due. A record that has failed 10 times becomes a dead letter: the group commits past it, leaving the record in its topic, and the subscription records a `DeadLetter` with its position, which a replay reads it back from.

What's never delivered counts as handled. Kafka Streams writes in transactions, and each one leaves a commit marker in every partition it wrote to, which takes up an offset but is never delivered. When a poll finds only those past the group's place, the consumer commits past them, and acknowledging a record passes over any before it.

`progress` and the backlog compare the group's place with each partition's end. Each node reports its own consumers' backlog in each partition it has, so Grafana's dashboard, which reads every node's, shows every partition, whichever node handles it, as [Telemetry](../operating/telemetry.md) explains.

Only one node sweeps, and a group chooses it too. The nodes join a consumer group on the `sweeper` topic, which has one partition, so Kafka assigns it to one node, and if that node goes, to another. `KafkaSweeper` follows the group on a thread of its own, and a sweep runs only where it says this node has the partition. The same node seeds, as [Running as a cluster](../operating/cluster.md#seeding) explains.

## Reading without a group

Not every reader wants to keep its place. Three read a topic and then forget it:

| Read | On Kafka |
|---|---|
| `follow`, for a live view | A consumer with no group, assigned every partition and seeking near the end |
| `read`, for a dead letter's replay | A consumer with no group, assigned the record's partition and seeking to its offset |
| `readAll`, for a rebuild or an entity's log | A consumer with no group, reading every partition, or only those it's asked for, from the start or after the positions it's given, a poll at a time, up to the end offsets it found first |

Following a topic takes a consumer and a thread of its own. If every browser tab had its own followers, a handful of tabs would tie up a lot of threads. So every client of `/events` shares one follower for each topic, which runs while any client is connected, as [The event stream over SSE](../design/events.md#the-event-stream-over-sse) describes.

## Avro

A broker needs bytes. So `KafkaEventLog` writes every event as Avro with `AvroCodec`. It uses Avro's single-object encoding, which puts a fingerprint of the writer's schema in front of the bytes, and names the record's type in a `commerce.type` header, so a reader knows which generated class to read it as. A reader knows the schemas it was built with, plus every earlier version of them, and a record written with any other schema fails to decode, and arrives as an `EventDecodeFailed`.

There's no schema registry. Every context runs in one process, built from the same IDL, so a registry would add a server without adding a check. If the contexts were deployed separately, that would change. They'd want a registry to share schemas and to refuse an incompatible change ([#24](../../PLAN.md#24-schemas-have-no-registry)).

The schemas are the contract. Each topic's records are declared in Avro IDL in `commerce-avro/src/main/avro`, one file per topic, such as `sales.avdl`, with shared types such as `Money` in `common.avdl`. `GenerateAvro`, a task in `build-logic`, turns them into Java classes under `io.dfox.commerce.avro`. Changing a schema changes what other readers can read, so it shows up as a schema change in review, where a renamed Kotlin property could slip by unnoticed.

Each event is its own record type, so its schema can change on its own, and a topic holds several types, as a sealed family does.

A mapping for each family converts both ways. `SalesAvro` and the others are in `commerce-avro`, which only Kafka's log and Kafka Streams' topologies use. Writing matches the sealed family exhaustively, so a new event doesn't build until it has a record. Reading checks each value as the domain does, with `Money.of` and `Sku.of` for example, and returns `EventDecodeFailed` for a value it refuses or a type the family doesn't have.

Values keep their meaning. IDs use Avro's `uuid` type and times its `timestamp-nanos`, so nothing is rounded. Money is a record of a decimal string and a currency, such as `{"amount": "20.00", "currency": "USD"}`. Avro's own decimals fix their number of places in the schema, and the number of places depends on the currency, so they don't fit. Product text is a map keyed by language tag, such as `es-MX`.

Operations share one schema. `OperationRecord` carries a JSON payload, so a new service error doesn't need a schema change.

Avro only builds classes it trusts when it reads a record, so that bytes from a topic can't name any class they like. `trustEventClasses()` adds the generated package, and `AvroCodec` only loads a class named in a header if it's in that package. A class that fails as it's loaded, as one named in the wrong case can on a filesystem that ignores case, such as macOS's, throws an error rather than an exception, which nothing reading a log would catch. So `AvroCodec` takes it as an unknown type too, and the record arrives as one that can't be read rather than stopping whatever reads it.

Every schema an event was ever written with stays readable. The topics keep events for good, so `commerce-avro/src/main/resources/avro-history` holds every released version of each record, one file per record. `./gradlew :commerce-avro:recordSchemas` adds the current ones, and `AvroCodec` reads a record written with any of them as the current class. `SchemaHistoryTest` fails if a schema has changed without being recorded, or if the current schema can't read an earlier version, which is what happens when a field is added without a default.

`AvroMappingTest` writes every event as Avro bytes and reads it back. It checks that each family has an example of every type, and that every enum value and payment error is covered.

Stored state uses the same encoding. Kafka Streams keeps each aggregate's current state as a record in `stored.avdl`, such as `stored.Cart`, in its stores and its state topics, so a repository doesn't have to replay its topic. A `StoredMapping` for each kind, such as `StoredCartAvro`, converts both ways, and each value keeps the record's type in front of its bytes, since a store's values have no headers. Reading checks values as the domain checks input, and rebuilds the aggregate with its `restore` factory, which only infrastructure may call (`SourceRulesTest` enforces this). If an aggregate's own invariants fail, it throws, since only corrupted state could cause that. The stored records go through the same history as events, and `StoredMappingTest` reads every status back.

## Staying broker-neutral

The messaging is shaped so that a broker plugs in without changing the domain, the services or the handlers. A few choices keep it that way:

- Positions are opaque. A `LogPosition` is only ever passed back to the log that made it, because a Kafka offset is a number in a partition, while a Pulsar `MessageId` isn't a number at all.
- The consumer reports outcomes and doesn't move a checkpoint itself. Kafka and Pulsar retry in different ways, so `Subscription` only says whether a record was handled, and the log carries that out.
- Logs carry events, not bytes. Encoding belongs to the log, so a broker's log can use its own format, such as Avro, and nothing outside it sees the bytes. A record the log can't read still arrives, as an `EventDecodeFailed`, so it's retried and set aside as a dead letter instead of being lost.
- There's one contract for every log. `EventLogContract`, in `commerce-messaging`'s test fixtures, says what a log must do, partition by partition, so another broker's log would be held to the same rules as Kafka's.
- Status is a backlog. Both brokers report how far behind a consumer is, but neither has one global position to compare against, so the panel shows a backlog and each partition's progress.

The table compares what the port asks for with how Kafka gives it, and with what Pulsar would use if someone built it:

| The port | On Kafka, as built | On Pulsar, if it were built |
|---|---|---|
| `publish` | An idempotent producer, waiting for every replica | A producer, sending and waiting |
| `EventLog`, split into streams by `streamOf` | A topic with 12 partitions, keyed by `TopicSpec.key` | A partitioned topic, or Key_Shared subscriptions |
| What the operations topic keeps | `retention.ms` of 7 days | A retention policy |
| `follow` for a live view | A consumer with no group, seeking near the end | A non-durable reader |
| `TopicServiceLog` | The same, through the shared producer | A producer, sending without waiting |
| `PartitionOffset` | The same: a partition and offset | A `MessageId` |
| A consumer group | A group, which shares the partitions out between the nodes | A Shared or Key_Shared subscription |
| A consumer group's committed offsets | `commitSync` as each record is acknowledged | Acknowledgements, kept by the broker |
| `retryLater` and backoff | Pausing the partition, and seeking back once it's due | Negative acknowledgement with a redelivery backoff |
| A dead letter after 10 attempts | Committing past it, leaving the record in its topic | A dead-letter policy |
| `read` for a replay | A consumer with no group, seeking to its offset | Reading a message by its `MessageId` |
| `readAll` for a rebuild | A consumer with no group, from the start up to the end offsets it found first | A reader from `MessageId.earliest` up to the last message ID it found first |
| `progress` and the backlog | The group's place against each partition's end | Subscription backlog |

What would still need work *(inferred)* is a schema registry with a compatibility rule, once the contexts are deployed separately and can no longer change together.

## Tests

`KafkaEventLogTest` runs `EventLogContract` on a broker in a container, from `KafkaTestServer` in `commerce-kafka`'s test fixtures. The contract checks that a record lands in the stream `streamOf` names, that a read can take only some streams, and that a consumer made again carries on from its group's place. The test adds what only Kafka shows: that two nodes in one group handle every record once between them, and that a node asking for a group again gets the same member.

What's built on the log, the aggregates and the sales report, is in [Kafka Streams](kafka-streams.md).
