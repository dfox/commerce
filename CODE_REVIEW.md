# Code Review Summary

**Reviewed:** the whole codebase at `9fd9019` (about 18,000 lines of main Kotlin and 3,700 of TypeScript), not a diff
**Risk Level:** Medium

There are no critical issues. The single-node, in-memory application is in good shape. Most of the findings are about what happens when Kafka, Redis or another node misbehaves: a transient failure can stop a background loop for good, or leave the Redis writer unusable. One finding is a domain bug that can oversell stock, which a test confirmed.

## How this was reviewed

- **Scope.** The request was for the whole codebase, so the skill's "only report what this change introduced" filter doesn't apply. Everything is reported against the current code.
- **Read in full:** the services, the aggregates (`Cart`, `Checkout`, `Order`, `Reservation`, `InventoryItem`, `Product`, `Money`), every repository, `EventSourcedRepository`, `Subscription`, `InMemoryEventLog`, `KafkaEventLog`, `KafkaOwnership`, `KafkaConnection`, `RedisStore`, the cluster package, `Dependencies`, `main.kt`, the HTTP routes, and `App.tsx`, `usePagedList.ts` and `money.ts`.
- **Skimmed or not read:** the Avro mappings and IDL, the `api` wire types, `commerce-validation`, `DeadLetterService`, `AdminApp.tsx` and the other admin components, the build logic, and the tests. Findings in those areas are missing rather than absent.
- **Verification.** Finding 1 was reproduced with a temporary domain test, which was then removed. The others come from reading the code and weren't run. `./gradlew check` wasn't run.
- **Accepted gaps are left out.** Anything listed under "Known gaps and open questions" in `README.md` isn't repeated here, such as the missing authentication on `/admin`, `/internal` and `/events`.
- **Confidence** is the skill's 0 to 100 score. Only findings at 70 or above are listed.

## Critical Issues (must fix)

None.

## High Priority

### 1. A pin decided with a stale time can oversell stock

`commerce-core/.../service/inventory/Inventory.kt:132`, `commerce-core/.../domain/inventory/InventoryItem.kt:175` (confidence 90, reproduced)

`CheckoutService.completeExisting` reads the clock once and passes that `at` through `beginCompletion`, `Inventory.pin` and each product's `StockChange.Pin`. Several saves happen between reading the clock and pinning each product. `InventoryItem.pin` checks `hold.isLiveAt(at)` against that old time, not against what the item has already done since.

What goes wrong:

1. A checkout's hold on the last unit expires at `T`.
2. The shopper clicks pay at `T - 1ms`. The checkout isn't expired at that time, so paying begins.
3. Another shopper starts a checkout at `T + 1ms`. The first hold has run out by then, so `InventoryItem.hold` gives them the same unit.
4. The first request's pin arrives, still carrying `T - 1ms`. The hold was live at that time, so it's pinned.
5. Both holds are now live against one unit. Both checkouts take money. The second `StockCommitted` throws `Invalid stock: On hand: -1` in `applyEvent`, so its `CheckoutPaid` event fails ten times and becomes a dead letter.

The window is the time between reading the clock and the item's pin being saved, which on Kafka is a few hundred milliseconds, at the moment a hold expires. The expiry sweep only closes it if it happens to run in that gap.

A fix is to make the item refuse the pin when its stock has been given away: `InventoryItem.pin` can refuse when pinning this hold would take `reservedAt` above `onHand`, or when `at` is earlier than the item's latest event. `applyEvent` for `StockPinned` could check the same invariant, so that a replay would catch it too.

### 2. A transient failure stops a background loop for good

`commerce-app/.../infrastructure/messaging/Subscription.kt:118`, `commerce-app/.../infrastructure/PeriodicJob.kt:14`, `commerce-app/.../EventLogger.kt:41`, `commerce-kafka/.../KafkaOwnership.kt:67` (confidence 85)

Each of these loops runs with no `try`/`catch` around its body. They're launched in Ktor's application scope, which has a supervisor job, so a loop that throws ends quietly while the server keeps serving.

- **Subscriptions.** `runOnce` catches what a handler throws, but not what the consumer throws. On Kafka, `poll`, `endOffsets` and `commitSync` (`KafkaEventLog.kt:524`) throw on a timeout or a broker restart. After one such failure that subscription never runs again, so returns stop being restocked or refunded, paid stock is never committed, and no dead letter is made, because nothing is being tried.
- **Ownership registration.** `main.kt:69` runs `StreamOwners.register()` every second in a `PeriodicJob`. `register` writes to Redis with a fence, and `RedisStore` throws if the stream was claimed again between `owned()` and the write, which is exactly what a rebalance does. After that the node never records the streams it takes over, so other nodes keep asking the previous owner and fail with `No node answered` after 20 seconds.
- **The logger.** `EventLogger.launchIn` starts one child coroutine for each log inside a plain `launch`. One consumer throwing cancels its siblings, so all logging stops, and logging is the application's only output.
- **The ownership thread.** An exception from `claims.claim` or `mark` inside `onPartitionsAssigned`, such as Redis being unreachable, leaves `poll` as anything but a `WakeupException`, so the thread ends and the node leaves the group for good.

The service sweeps are fine, since `expireReservations`, `recoverCompletions` and `updateSnapshots` catch their own failures.

A fix is for each loop to catch `Exception` (rethrowing `CancellationException`), report it, wait a moment and carry on, which is what the services' background methods already do.

### 3. A Redis write that's interrupted leaves the writer inside a transaction

`commerce-redis/.../RedisStore.kt:112` (confidence 75)

`tryToWrite` sends `MULTI`, queues the changes and sends `EXEC` on the one `writer` connection, with nothing to send `DISCARD` if it stops in between. Two things can stop it:

- **Cancellation.** A save waits for its projection inside `withTimeoutOrNull(PROJECTION_WAIT)` (`EventSourcedRepository.kt:243`). If Redis is slow enough for that to time out, the coroutine is cancelled at one of the `await()` calls between `MULTI` and `EXEC`.
- **An exception while queuing**, such as `codecOf` finding no codec for a value.

The `writing` mutex is released, but the connection is still inside `MULTI`. The next write's `WATCH` or `MULTI` is refused by Redis (`WATCH inside MULTI is not allowed`, `MULTI calls can not be nested`), and so is every write after it, until the process restarts.

A fix is to run the transaction in `withContext(NonCancellable)`, and to send `DISCARD` in a `catch` before rethrowing.

## Medium Priority

### 4. A start that stops after recording its checkout leaves a checkout that doesn't hold its cart

`commerce-core/.../service/sales/checkout/CheckoutService.kt:175`, `:87` (confidence 80)

`recordAndHold` saves `CheckoutStarted` and then saves `CartCheckoutStarted`. If the second save returns an error, `endOwnCheckout` cleans up. If it throws instead, such as a projection timeout, or the process stops between the two, the checkout stays active and the cart isn't held.

After that, `tryToStart` finds the open checkout and returns it as it is (line 87), without noticing that the cart doesn't name it. The cart can then be edited, because it isn't held. Paying buys the checkout's original lines, and `checkOutCart` returns early because the cart isn't held, so the cart keeps its items.

README gap 16 covers the stop one step earlier, between reserving and recording. This is the next step along, and nothing covers it. A fix is for `tryToStart` to hold the cart when the open checkout doesn't, at the cart version the checkout recorded, and to end the checkout if the cart has moved on.

### 5. A request to another node is sent again after a timeout, even when it isn't safe to repeat

`commerce-app/.../infrastructure/cluster/ClusterNodes.kt:27`, `commerce-app/.../infrastructure/cluster/HttpNodeTransport.kt:29` (confidence 75)

`HttpNodeTransport.post` returns null for any `IOException`, which includes a request timeout and a connection that drops after the owner did the work. `ClusterNodes.send` treats null as "ownership is moving" and sends the request again.

- **Stock changes.** `StockChange.Receive` and `StockChange.Remove` carry no identity, so one sent twice is applied twice (`EventSourcedInventoryRepository.kt:63`). Holds, pins, releases and returns are safe, since each is keyed by a reservation or a restock.
- **Saves.** A save that the owner made, and that's sent again, comes back as a version conflict. Callers such as `recordAndHold` treat a refusal there as a bug and throw.

A fix is to give `Receive` and `Remove` a request ID that the item refuses the second time, as `Return` has, and to retry only when the request can't have reached the owner, such as a refused connection.

### 6. On Kafka, each `/events` client holds six consumers and six threads

`commerce-kafka/.../KafkaEventLog.kt:232` (confidence 75)

`follow` makes a new `KafkaConsumer` and blocks a thread in `poll` for as long as its collector lasts. `EventRouting` follows six topics for each connection. `Dispatchers.IO.limitedParallelism(1)` isn't bound by the IO dispatcher's 64 threads, so nothing caps this. Every open shop page costs six broker connections and six threads, and `/events` needs no authentication.

A fix is one shared follower for each topic, feeding a `SharedFlow` with a small replay, which every client collects.

## Low Priority / Suggestions

- **`CheckoutService.kt:691`: a conflict can reach a route that throws on it** (confidence 70). `refusalAfter` decides again on the latest checkout and falls back to the `CheckoutVersionConflict` when that decision succeeds. That happens when another request began and abandoned paying in between, which leaves the checkout active at a later version. `ShopRouting.kt:184` treats the conflict as impossible and throws, so the shopper gets a 500. `change` could save the second decision instead.
- **`EventSourcedCartRepository.kt:107`: the snapshot's lock doesn't cover other nodes** (confidence 70). The KDoc says the cart's lock means no save is being projected meanwhile. In a cluster the sweeper node snapshots carts that other nodes own, with its own lock. A save projected between `rebuild` and `store.write` is taken out of `BEHIND_SNAPSHOT` again, so that cart's snapshot stays one event behind until its next change. Reads stay correct, since they replay from the snapshot.
- **`InMemoryEventLog.kt:118`: `hashCode().absoluteValue` can be negative** (confidence 80). `Int.MIN_VALUE.absoluteValue` is still `Int.MIN_VALUE`, so a key with that hash gives a negative partition and an `IndexOutOfBoundsException`. It's a one in four billion key. `StripedLocks` already uses `mod`, which is right.
- **`Dependencies.kt:293`: seeding doesn't finish a product's stock** (confidence 80). The KDoc says that passing over a product whose SKU is taken "also finishes a seed that stopped part way". A seed that stopped between saving a product and receiving its stock leaves that product with no stock on every later start, since the duplicate SKU skips the stock too.
- **`frontend/src/usePagedList.ts:74`: an older reload can replace a newer one** (confidence 70). `load` counts generations but doesn't check its own after awaiting, and `reload` passes no abort signal. Two reloads that overlap can finish in either order, and the slower one's list is what stays on the page. `showMore` already checks the generation, and `load` could do the same.

## Good Practices

- **The domain is strict and easy to follow.** Aggregates decide and apply separately, `applyEvent` checks the sequence number and every transition, and types such as `HeldCart` and `CompletingCheckout` make the safe path the only one.
- **Errors are exhaustive at every layer.** Each `when` over an error family names every case, and the impossible ones throw with a reason, so a new error can't be forgotten.
- **Every step of a process is written to be repeated.** Holds, pins, commits, returns and refunds are keyed, and the comments say why each is safe the second time.
- **Money is exact.** `BigDecimal` at the currency's scale on the server, decimal strings on the client, and no arithmetic in the browser.
- **The comments explain why.** The reasoning for each ordering in `CheckoutService` and `Inventory` made this review possible, and the README's known gaps are honest about what's left.
- **The seams are tested by contract.** `EventLogContract` and `StoreContract` hold every log and store to the same behaviour.
- **The frontend is careful.** Loading states are discriminated unions, requests are cancelled in effect cleanups, and the server is treated as the source of truth after every action.
