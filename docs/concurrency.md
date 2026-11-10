# Concurrency

[← README](../README.md)

The repositories use different strategies because they protect different things.

| | Cart, product, checkout, order and reservation | A product's stock |
|---|---|---|
| Strategy | Optimistic, per aggregate | Pessimistic, per product |
| Mechanism | A lock per aggregate, held while the version is checked and the event is saved to its topic | The product's lock, held while the change is decided and saved |
| On contention | A version conflict, such as `CartVersionConflict`, mapped to 409 or decided again | Callers wait for that one product |
| Atomic unit | One event on one aggregate | One event on one product |

**Carts:** a cart is usually changed by one person, so conflicts should be rare. A conflict is reported to the caller and not retried, because the caller's decision was based on a state that no longer exists. Both reasons are *(inferred)*.

**Products:** a stale edit could silently undo someone else's price change, so the caller sends the version it read, because the form may have been open for a while. A SKU belongs to no one product, so no product's lock can protect it: a new product claims its SKU with `putIfAbsent` before its event is saved, and gives it back if the save fails, so only one of two racing creates can get it.

**Checkouts:** the version check is what lets only one request begin paying for a checkout. Of two completions, or a completion racing a cancel or the sweep, the one that saves second gets a conflict, decides again from the latest checkout, and reports why it can't go ahead, such as `CHECKOUT_IN_PROGRESS`.

**Stock:** many checkouts hold the same popular product at once, so optimistic saves would conflict over and over, and one could give up. `InventoryRepository.change` decides and saves a product's change holding that product's lock, so they take turns instead, and a product never oversells, which `testConcurrentReservationsNeverOversell` checks with 50 at once. Only that product waits, where inventory used to be one lock for everything.

**Reservations:** a reservation is changed only by its own steps and the sweep, so they're optimistic, and a step decides again if the sweep got there first. A reservation spans products, so holding every line or none is a [process](domain.md#reservations-are-a-process-across-products) rather than one change, and a request that's short partway gives back what it took.

**Across aggregates**, there's no shared transaction. The checkout decides, and the cart and inventory follow it: it holds the cart so its items can't change, and pins its reservation while it's paid for. See [Checkout](checkout.md#the-checkout-holds-the-cart).
