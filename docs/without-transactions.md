# Saving without log transactions

[← README](../README.md)

This is how saving stopped using Kafka transactions, in two phases, both done. Each phase leaves the build passing and the server working as before, so the work can stop after either one.

## Why there were transactions

Every save was a Kafka transaction, for two reasons:

| Reason | Where | What a transaction gives |
|---|---|---|
| **A change other contexts must hear of** | `EventSourcedCheckoutRepository` and `EventSourcedOrderRepository` publish the `SalesIntegrationEvent` that `integrationEventFor` gives, through `AggregateLog.record(event, alsoPublish)` | The aggregate's event and its integration event are both in their topics, or neither is |
| **Fencing a node that lost its partitions** | Every save, through `KafkaTransactions`, under the partition's own transactional ID, such as `commerce.writer-p7` | Once a new owner starts its producer, Kafka refuses the old owner's writes. See [Running as a cluster](cluster.md#fencing-a-node-that-doesnt-know-it-lost-its-partitions). |

Transactions brought costs of their own:

- **Every save waits longer.** The transaction adds a few milliseconds to every save, as [known gap 29](../README.md#choreography) says.
- **Readers have to work around commit markers.**
  - Consumers read only committed records.
  - A commit marker takes an offset that's never delivered, so the consumer commits past the markers left at the end of a partition.
  - A commit can show in one partition a moment before another, which is why `projectThrough` tries again until its event appears.
- **A read can't compare positions.** A copy's position never reaches a marker's offset, so a read of another node's partition has to ask that node to catch up.

## The idea

- **A save writes to one topic.** Integration events are derived afterwards from the domain topic, which is already the record of truth, so it can do the job an outbox does.
- **Fencing moves into the log.** Each record carries its writer's epoch. A new owner writes a claim marker before it saves anything. Every reader drops a record that comes after a claim and carries an older epoch.

Neither uses a timestamp. Epochs come from a counter and order comes from the log, as now.

## Phase 1: integration events derived from the domain topics (done)

**A translator publishes sales' integration events.** `sales-from-checkouts` reads the `checkouts` topic and `sales-from-orders` reads `orders`, and each is an `IntegrationEventTranslator`, in `infrastructure.messaging`, that publishes what `integrationEventFor` gives to `sales`. The repositories save with `record(event)` and write to their own topic alone. See [Translating a change for other contexts](processes.md#translating-a-change-for-other-contexts).

**Events carry what their integration events need.** `integrationEventFor` is on each event family's companion, `CheckoutEvent` and `OrderEvent`, and works from the event alone, since the aggregate may have moved on by the time the translator reads it:

| Event | Read from the aggregate before | Now carries |
|---|---|---|
| `CheckoutCompleted` → `CheckoutPaid` | `reservationId` | `reservationId` |
| `ReturnRestocked` → `RefundRequested` | `captureId` and the return's amount | `captureId` and `amount` |

**Topics written before this can't be read.** The new fields have no defaults, so the domain never sees a missing value, and the two records' schema histories start again with them. Older topics have to be cleared with `./reset.sh`. That was chosen over nullable fields or filling values in from the aggregate. For the same reason, a translator starts from the beginning of its topic, which is empty after a reset.

**Partitions line up.** An order has its checkout's ID, and sales events are keyed by order, so a checkout's, order's and sales' records with the same key are in the same partition number. A translator publishes through the sales topic's `AggregateLog`, so only the partition's owner writes it, in a transaction under the partition's ID, fenced as a save is. `SourceRulesTest` lets `IntegrationEventTranslator` use an `AggregateLog`, as well as repositories.

**A second copy is passed over by its reader, not prevented by its writer.** The plan had the translator read its own output to write each integration event once. That needed the log to keep each record's source position and read back a partition's last records, which `EventLog` can't do. Instead:

- A translator that stops after publishing, before acknowledging its event, publishes the integration event again. The group acknowledges each event before handling the next, and only the partition's owner publishes, so the second copy comes straight after the first among what that translator publishes to the partition.
- `inventory-from-sales` and `payments-from-sales` already allow for a repeat.
- `product-sales` remembers, for each partition, the last sale or refund it counted, and passes over the same one straight after itself. That's one value per partition, so it still remembers nothing per order, and a rebuild does the same.

This relies on the group acknowledging each record before the next. If acknowledgements were batched, as known gap 26 suggests, a crash could repeat a run of integration events, and `product-sales` would need to remember more.

**A translation that keeps failing becomes a dead letter**, after the log's limit of about 80 seconds, as any subscription's failure does, and its integration event waits until it's replayed. That's in known gap 20.

**Integration events arrive a little later**, after one more consumer hop, and `CheckoutPaid` and `SaleRecorded` now come from two topics, so their order can change. Nothing relies on it *(inferred)*.

**What went:** `alsoPublish`, and `publishTogether` with several publications. `LogTransactions.publish` takes an `AggregateChange` of one record, still in a transaction, for fencing, until phase 2.

**Tests:** `IntegrationEventTranslatorTest` checks what's published, that a group that acknowledged an event doesn't publish it again, and that a lost confirmation publishes it twice. `StoredProductSalesReportTest` checks that a sale and a refund published twice in a row are counted once, kept up and rebuilt alike. The service tests that read sales run a translator.

## Phase 2: fencing in the log (done)

**Kafka needs Redis.** A node on Kafka refuses to start without `REDIS_URL`, as it already did the other way round. Epochs must only go up, and a counter in memory would start again below the claims already in the topics after a restart, so the claims live in Redis, through `StoreClaims`.

**One claim per partition.** When the ownership group assigns a node a partition, `KafkaOwnership` claims it in the store, writes a claim marker with that epoch to the partition in every topic, and only then counts it as owned. `Ownership.owned()` gives each stream's epoch rather than the group's generation, and every write the node makes for the stream uses it: records in the log, the projection's fences in the store, and `StreamOwners`. Claims made by each repository's projection, and by `StreamOwners`, are gone.

**Each record carries its writer's epoch**, in a Kafka header, so the Avro schemas don't change. A record written by something that never claims a stream, such as a report on the operations topic, has none, and is never fenced off, so writers that don't need fencing don't need claims.

**Every reader leaves out stale records**, through `StreamEpoch`: in a stream, a record written with an epoch lower than a claim marker's before it isn't delivered, and claim markers never are. That's in both logs, for `readAll`, consumers and `follow`, and `EventLogContract` holds them to it.

**Positions carry the epoch in force.** `PartitionOffset` has an epoch, written into its text only when there is one, so positions kept before still read. A projection that starts from the store's position, or a consumer from its group's committed offset, whose metadata holds the epoch, knows which claim it's under without reading the partition from the start. `follow` starts near the end without one, so it can show a fenced record until it reads a claim marker, which is known gap 34.

**A writer checks its claim after writing**, rather than reading its record back. Once the log has a record, `AggregateLog.record` asks `Ownership.holds`, which reads the partition's latest claim from Redis. If no later claim has been made, any later claim marker comes after the record, so it's kept. If one has, the save fails, though the record may have come before the marker and be kept. Then it's like a confirmation that was lost: the caller sees a failure, a repository marks the aggregate unsure, and a translator doesn't acknowledge its event, so the new owner translates it again, straight after the first copy. A record is never counted as saved and then left out. That's one read from Redis per save, rather than reading the topic again.

**What's never delivered counts as handled.** A consumer commits past claim markers and fenced records, with the epoch in force there, and an acknowledgement may skip records the last poll fenced off. A claim marker counts toward a group's backlog until its next poll.

**What went:** `KafkaTransactions`, `LogTransactions`, `AggregateChange` and `Publication`, the transactional producers, and the `transactions` on `Topics` and `KafkaTopics`. `read_committed` stays, since topics written before this still hold transactions' commit markers, which are passed over as before.

**Tests:**
- `EventLogContract`: what an earlier epoch writes after a claim is left out by `readAll`, consumers and `follow`. A read starting after a claim still leaves it out. A group moves past it and remembers the claim when made again. A record written without a claim is never left out. A change is written with its node's epoch, and one whose claim was overtaken isn't counted as saved.
- `KafkaOwnershipTest`: a node claims each partition it takes over. A node whose stream another claims can't save in it, and what it writes is left out, on a real broker.
- `StoreContract`: the latest epoch a stream was claimed with.
- `EventSourcedRepositoryProjectionTest`: a node that lost its stream can't save, and its event, though in the log, isn't counted.

## Comparison

| | Before | After both phases |
|---|---|---|
| A change other contexts hear of | Written with the change, as one transaction | Derived afterwards, at least once, a little later |
| A stale owner's write | Refused by Kafka | Written, but never delivered to any reader, and its save fails |
| Per save | One transaction, with its markers | One write, and one read of the claim from Redis |
| Kafka without Redis | Allowed | Refused |
| New moving parts | | Two translator subscriptions, an epoch on every record, claim markers, claims in Redis |
| What the guarantees rest on | Kafka transactions | This code, tested by `EventLogContract` against both logs |

## Decisions

- **A translator gives up as a subscription does**, after the log's limit, and its event becomes a dead letter.
- **Events carry what their integration events need**, so `ReturnRestocked` carries `captureId` and the amount, and `CheckoutCompleted` its `reservationId`.
- **Topics written before that need a reset**, rather than nullable fields.
- **Kafka needs Redis**, which keeps the claims, rather than running without fencing or keeping epochs in Kafka.

## Fixed before phase 1: a new owner checked saves against a copy that was behind

A new owner could accept a save that conflicted with one the old owner made, and phase 2's step 3 relies on a takeover catching up, so this was fixed first.

**How it happened:**

1. The old owner's save of version 2 reached the topic.
2. The old owner paused, or crashed, before projecting it, so the store still said version 1.
3. The partition moved to a node that was already running, whose repository had run its projection before, for other partitions.
4. A save decided from version 1 arrived at the new owner, such as from a request that read the cart before step 1.
5. `withLock` only ran the projection on a repository's first use or for an aggregate marked unsure. Neither was true, so the version check read version 1 from the store and accepted the save.

The topic then held two version 2s, and the projection's `applyEvent` would throw on the second, so that partition's copy could no longer be read. It needed a cluster and a pause or crash during a save. One node on its own was safe.

**The fix:** `withLock` runs the projection before a save if the node's owned streams have changed since the projection last ran, which `positionsOwned` records. `testANodeThatTakesAStreamOverChecksASaveAgainstThePreviousOwnersLastSave` checks that the save above now gets a conflict.
