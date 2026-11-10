# Concurrency

[← README](../README.md)

The repositories use different strategies because they protect different things.

| | Cart, product, checkout and order | Inventory |
|---|---|---|
| Strategy | Optimistic, per aggregate | Pessimistic, one global lock |
| Mechanism | Version check on save, inside `ConcurrentHashMap.compute` | Coroutine `Mutex` guarding all state |
| On contention | A version conflict, such as `CartVersionConflict`, mapped to 409 or decided again | Callers wait |
| Atomic unit | One event on one aggregate | A change across many products and reservations |

**Carts:** a cart is usually changed by one person, so conflicts should be rare. A conflict is reported to the caller and not retried, because the caller's decision was based on a state that no longer exists. Both reasons are *(inferred)*.

**Products:** a stale edit could silently undo someone else's price change, so the caller sends the version it read, because the form may have been open for a while. A SKU is claimed with `putIfAbsent` in the same step, so only one of two racing creates can get it.

**Checkouts:** the version check is what lets only one request begin paying for a checkout. Of two completions, or a completion racing a cancel or the sweep, the one that saves second gets a conflict, decides again from the latest checkout, and reports why it can't go ahead, such as `CHECKOUT_IN_PROGRESS`.

**Inventory:** a reservation must hold every line or none, across several products, and must never oversell. One mutex makes that simple to get right, and `testConcurrentReservationsNeverOversell` checks it. The cost is that all stock operations are serialized, which is fine in memory and maps to a transaction in a database.

**The `Change` scope** keeps inventory writes under the lock. Every write runs through `change { … }`, which runs a block under the lock while collecting new events, and puts them in the outbox before releasing it, so they're there in the order they happened. Helpers that write state, such as `append` and `applyRelease`, are methods on the private `Change` inner class, so they can only be reached inside a `change` block. Read helpers such as `findDueReservations` rely on their callers holding the lock.

**Across aggregates**, there's no shared transaction. The checkout decides, and the cart and inventory follow it: it holds the cart so its items can't change, and pins its reservation while it's paid for. See [Checkout](checkout.md#the-checkout-holds-the-cart).
