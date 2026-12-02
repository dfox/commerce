# Concurrency

[← README](../../README.md)

There's no single right way to handle two requests that change the same thing at once. It depends on what's being protected and how often the requests really collide. So the repositories don't all use the same strategy. Most are optimistic, and a product's stock takes turns.

Both rest on the same thing. Every aggregate has a single writer, which takes its changes one at a time, so two changes to one aggregate never interleave, wherever they came from. What differs is what the writer does with a change. [Kafka Streams](../infrastructure/kafka-streams.md#any-node-saves-anything) explains how the writer works across nodes.

| | Cart, product, checkout, order and reservation | A product's stock |
|---|---|---|
| Strategy | Optimistic, per aggregate | Pessimistic, per product |
| Mechanism | The aggregate's writer checks each event's version against the aggregate, and saves it | The product's writer runs each command on its stock as it is, and saves the event it makes |
| On contention | A version conflict, such as `CartVersionConflict`, mapped to 409 or handled again | Callers wait for that one product |
| Atomic unit | One event on one aggregate | One event on one product |

## Carts

A cart is usually changed by one person, so conflicts should be rare. When one does happen, it's reported to the caller and not retried. The caller decided what to do based on a cart that no longer exists, so retrying for them would just be guessing. Both of these reasons are *(inferred)*.

## Products

Imagine two admins editing the same product. One changes the price, and the other, whose form has been open for half an hour, fixes a typo in the description. If the second save simply overwrote the product, it would quietly put the old price back. So the caller sends the version it read, and a save from a stale form is refused.

SKUs need something more. A SKU doesn't belong to any one product, so no product's version can protect it. Therefore a new product's ID is chosen so that it goes to the same writer as every other product with its SKU, which keeps every SKU it has given out, and refuses one that's taken ([Kafka Streams](../infrastructure/kafka-streams.md#keys-kept-in-one-partition) explains how). If two admins create products with the same SKU at the same moment, only one of them gets it.

## Checkouts

The version check is what makes sure only one request can begin paying for a checkout. Say a shopper double-clicks "Pay", or a payment races a cancel or the expiry sweep. Whichever saves second gets a conflict. It then handles its command again on the latest checkout and reports why it can't go ahead, such as `CHECKOUT_IN_PROGRESS`.

## Stock

Stock is where optimistic locking stops working well. A popular product can be held by many checkouts at once, and if they all saved optimistically they'd conflict over and over, and one might give up. So `InventoryRepository.change` sends the command itself, and the product's writer runs it on the stock as it is, and saves the event it makes, so the checkouts take turns. That way a product never oversells. The test `concurrent reservations never oversell` checks this with 50 checkouts at once. Only that one product waits, so checkouts of different products don't get in each other's way.

## Reservations

A reservation is only changed by its own steps and by the sweep, so optimistic locking is fine. If the sweep gets there first, the step simply handles its command again. A reservation can cover several products, though, and holding every line or none of them can't be one change. It's a [process](domain.md#reservations-are-a-process-across-products), and if a request runs short partway through, it gives back what it already took.

## Across aggregates

There's no transaction that spans aggregates. Instead, the checkout decides and the cart and inventory follow it. The checkout holds the cart so its items can't change, and pins its reservation while it's being paid for. How that works is covered in [Checkout](checkout.md#the-checkout-holds-the-cart).
