# Saving without log transactions

[← README](../README.md)

This is a plan for saving events without Kafka transactions. Phase 1 is done. Each phase leaves the build passing and the server working as before, so the work can stop after either one.

## Why there are transactions now

Every save is a Kafka transaction, for two reasons:

| Reason | Where | What a transaction gives |
|---|---|---|
| **A change other contexts must hear of** | `EventSourcedCheckoutRepository` and `EventSourcedOrderRepository` publish the `SalesIntegrationEvent` that `integrationEventFor` gives, through `AggregateLog.record(event, alsoPublish)` | The aggregate's event and its integration event are both in their topics, or neither is |
| **Fencing a node that lost its partitions** | Every save, through `KafkaTransactions`, under the partition's own transactional ID, such as `commerce.writer-p7` | Once a new owner starts its producer, Kafka refuses the old owner's writes. See [Running as a cluster](cluster.md#fencing-a-node-that-doesnt-know-it-lost-its-partitions). |

Transactions bring costs of their own:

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

## Phase 2: fencing in the log

**Each record carries its writer's epoch**, in a Kafka header, so the Avro schemas don't change. A record without one has epoch 0, which covers everything written before this change and a node on its own.

**The epoch is the store's claim.** `Store.claim(log, stream)` already gives a number that only goes up, from Redis `INCR`. Using it for the log too means the log and the store are fenced by the same number. Today the projection claims a stream the first time it writes it after a takeover. The claim has to move earlier, to the takeover itself, so it comes before the marker:

1. **Kafka assigns this node partition 7.**
2. **For each topic, the node claims `p7` in the store** and writes a claim marker with that epoch to partition 7, before it starts owning the partition. A marker is a record with a header and no event, and readers never see it.
3. **The node's projections catch up through their markers before it saves anything.** A read already runs the projection to the topic's end, and the end includes the marker.
4. **Its saves are stamped with that epoch.**

`KafkaOwnership` is in `commerce-kafka`, which can't depend on `commerce-store`. So `Ownership` needs a takeover hook that `Dependencies` fills in, and the log needs a call such as `EventLog.claim(stream, epoch)`, which writes the marker and remembers the epoch to stamp later records with.

**Every reader drops stale records.** The rule is inside the log, so subscriptions, the logger, `/events` and the projection all get it without doing anything:

> In a stream, a record whose epoch is lower than that of a claim marker before it is never delivered.

Records written before the marker stay valid, since the old owner was still the owner as far as the log can tell. `EventLogContract` gains this rule, so the in-memory log and Kafka's both keep it.

**A node that has lost its stream learns of it at once.** A save waits until its projection reads its event back. If the projection finds a claim marker with an epoch higher than this node's own in a stream it thinks it owns, the log throws. The save fails and the aggregate is marked unsure, as for any failed save. Without this, the save would wait the full 10 seconds of `PROJECTION_WAIT`. The store's fence refuses the old owner's copy as well, as it does now.

**Writes use one idempotent producer per node** (`enable.idempotence`, `acks=all`), so a retry doesn't write a record twice.

**What goes:** `KafkaTransactions`, `LogTransactions`, `AggregateChange`, the transactional producers and their IDs, the `SourceRulesTest` rule about transactions, and the consumer's step past commit markers. `read_committed` can stay, since it changes nothing once there are no transactions.

**What it allows later:** a read of another node's partition could compare the copy's position with the topic's end, rather than asking the owner to catch up. That's left out of this plan.

**Tests:**
- `EventLogContract`: a record with an old epoch after a claim isn't delivered to a consumer, `readAll` or `follow`; records before the claim are; and a reader that finds a later claim in a stream it owns throws.
- `KafkaOwnershipTest`'s stale-owner test keeps passing, now through the marker rather than a transaction.
- `EventSourcedRepositoryProjectionTest`: a node whose stream was claimed has its save fail rather than time out.

## Comparison

| | Before | After both phases |
|---|---|---|
| A change other contexts hear of | Written with the change, as one transaction | Derived afterwards, at least once, a little later |
| A stale owner's write | Refused by Kafka | Written, but never delivered to any reader, and its save fails |
| Per save | One transaction, with its markers | One write |
| New moving parts | | Two translator subscriptions, an epoch on every record, claim markers and a takeover hook |
| What the guarantees rest on | Kafka transactions | This code, tested by `EventLogContract` against both logs |

## Decisions

- **A translator gives up as a subscription does**, after the log's limit, and its event becomes a dead letter.
- **Events carry what their integration events need**, so `ReturnRestocked` carries `captureId` and the amount, and `CheckoutCompleted` its `reservationId`.
- **Topics written before that need a reset**, rather than nullable fields.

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
