# Saving without log transactions

[← README](../README.md)

This is a plan for saving events without Kafka transactions, and nothing in it is built yet. Each phase leaves the build passing and the server working as before, so the work can stop after either one.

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

## Phase 1: integration events derived from the domain topics

**A translator publishes sales' integration events.** A new subscription, `sales-from-checkouts`, reads the `checkouts` topic, and `sales-from-orders` reads `orders`. Both publish what `integrationEventFor` gives to `sales`. The repositories go back to saving with `record(event)`. The translator only moves events between topics, so it's infrastructure, in `infrastructure.sales`, as the repositories are.

**The translator needs what the integration event says, and the event should carry it.** Today `integrationEventFor` reads the aggregate as well as the event. The translator would have to read it from the repository's copy, which is at the topic's end rather than at that event. Instead, every event that other contexts hear of carries what they need:

| Event | Reads from the aggregate today | Change |
|---|---|---|
| `CheckoutCompleted` → `CheckoutPaid` | `reservationId` | `CheckoutCompleted` carries `reservationId` |
| `ReturnRestocked` → `RefundRequested` | `captureId` and the return's amount | `ReturnRestocked` carries `captureId` and `amount` |
| Every other order event | Nothing beyond the event | None |

`integrationEventFor` then becomes a function of the event alone, on the event family's companion, so nothing can translate an event with state from after it.

**Old records have no values for the new fields.** Each new field needs a default in the IDL, so it's null in older records, as `SchemaHistoryTest` requires. The domain fields stay non-null, so the domain doesn't have to deal with missing values. The repository fills them in from the aggregate when it reads an old record back. The translator reads an old record the same way, so it needs the repository only for records written before this change. `recordSchemas` records the new schemas.

**Partitions already line up.** An order has its checkout's ID, and the sales events are keyed by order, so checkout, order and sales records with the same key are all in the same partition number. The node that owns `p7` translates `p7`'s checkout and order records into `sales` `p7`.

**A crash can publish an integration event twice.** That breaks one reader today:

| Reader | Handles a second copy? |
|---|---|
| `inventory-from-sales` | Committing a reservation or restocking under a restock ID that's already done changes nothing *(inferred: check while doing this)* |
| `payments-from-sales` | Refunds carry an idempotency key *(inferred: check while doing this)* |
| `product-sales` | **No.** It skips records at or before its place in the log. A second copy has a later position, so it would count the sale twice. |

Rather than changing every reader, the translator should **write each integration event once**:

- **Each `sales` record names its source**, the source topic's position, in a Kafka header (as a field of the in-memory record).
- **The owner is the only writer.** The node that owns a `sales` partition is the only one that writes to it.
- **It resumes from its own output.** When the owner takes the partition over, it reads the last records it wrote there. For each source topic it starts after the last source position it finds, not at the group's committed place.

Readers then stay as they are. Once phase 2's fencing is in, a node that lost its partition can't add copies either. Until then, the transaction fences it.

**A translator that fails turns into a dead letter.** It retries as any subscription does, and gives up after the log's limit, about 80 seconds, which is what known gap 20 describes. The source event then becomes a dead letter, and until someone replays it, its stock isn't sold or its refund isn't asked for. A transaction can't partly fail, so this risk is new. It's accepted: a translator that never gave up would hold up its whole partition for as long as `sales` was down. It goes in the known gaps beside gap 20.

**Integration events arrive a little later**, after one more consumer hop. Nothing I found relies on `CheckoutPaid` and `SaleRecorded` arriving in a particular order *(inferred)*. Their order can change, because they now come from two topics.

**What goes:** `alsoPublish`, `Publication` and `publishTogether` with several publications. The transactions stay, for fencing, until phase 2.

**Tests:**
- A purchase and a return still settle, through the translator.
- A translator that stops after publishing and before acknowledging doesn't publish again on restart.
- `product-sales` counts each sale once after that restart.
- `ClusterTest`'s purchase across two nodes still settles.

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

| | Now | After both phases |
|---|---|---|
| A change other contexts hear of | Written with the change, as one transaction | Derived afterwards and written once, a little later |
| A stale owner's write | Refused by Kafka | Written, but never delivered to any reader, and its save fails |
| Per save | One transaction, with its markers | One write |
| New moving parts | | Two translator subscriptions, an epoch on every record, claim markers and a takeover hook |
| What the guarantees rest on | Kafka transactions | This code, tested by `EventLogContract` against both logs |

## Decisions

- **A translator gives up as a subscription does**, after the log's limit, and its event becomes a dead letter.
- **Events carry what their integration events need**, so `ReturnRestocked` carries `captureId` and the amount, and `CheckoutCompleted` its `reservationId`.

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
