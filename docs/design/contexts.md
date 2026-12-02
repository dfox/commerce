# Bounded contexts

[← README](../../README.md)

In a store, "product" means different things to different people. To the catalog it's a name, a description and a price. To the warehouse it's a count on a shelf. If one model tries to be both, every change to one side risks breaking the other. So the domain is split into bounded contexts. Each one has its own model and its own language, and changes for its own reasons. Each context only uses what the context map below allows from the others, and `SourceRulesTest` checks that it does.

## Domain Driven Design

Domain Driven Design is an extremely complex topic which this tutorial will not cover in detail. I highly recommend reading Eric Evans' book in its entirety. It took me several reads to understand it. If you do you will be rewarded. It's had an incredible impact on the industry and can be considered one of those essential tomes.  I will do my best to convey the essential concepts as it relates to this demo, but there's no way to provide the detail that the book provides.

## The contexts

| Context | Domain packages | What it knows |
|---|---|---|
| Catalog | `catalog.product`, `catalog.attribute`, `catalog.family`, `catalog.showcase`, `catalog.published` | What the store sells: SKUs, names and descriptions in each language, attributes and their values, and prices, with every version, the families that some of them are versions of one thing in, and the showcases that feature some of them |
| Inventory | `inventory`, `inventory.published` | How much of each product is on hand and held. A `Reservation` holds stock for an opaque holder until a time, and returned stock comes back under a `RestockId`. It knows nothing about carts, checkouts, prices or orders. |
| Sales | `sales.cart`, `sales.checkout`, `sales.order` | Shopping, buying and returning: carts, the `Checkout` that fixes prices and decides whether a purchase can go ahead, and orders with their returns |
| Payments | `payments` | Taking and refunding money, in the language of card processors' APIs |

Each context is a package under `domain`, and the same names group `service`, such as `service.sales.checkout`, and the infrastructure that belongs to one context, such as the product search in `infrastructure.catalog.search`. The repositories are in `commerce-kafka`, beside the [Kafka Streams](../infrastructure/kafka-streams.md) topology they save through.

A few things sit outside the contexts. Reporting, such as revenue and product sales, is a read side built from sales' events, in `service.reporting`, and counted in `commerce-kafka`. `AdminService` serves the admin page, which spans every context, so it lives in `service.backoffice`. Dead letters, in `domain.operations.deadletter`, are about running the application and not about the business. So operations isn't a context either, and no context depends on it. There's more on that in [Dead letters](processes.md#dead-letters).

## The map

```
          Catalog                Inventory               Payments
              │                     ▲      │                ▲     │
  ProductId,  │      calls for      │      │ StockRestocked │     │ conformist:
  Sku, Product│      holds, and     │      │                │     │ sales speaks the
  Translations│      ReturnAccepted,│      │   RefundRequested    │ processor's language,
  (shared     ▼      CheckoutPaid   │      ▼                │     ▼ RefundSucceeded/Rejected
   kernel) ──────────────────────▶   Sales   ─────────────────────
                                       │
                                       ▼ SaleRecorded, RefundIssued
                                   Reporting
```

Inventory's and the catalog's domains don't depend on sales at all, not even on its IDs. That's why a reservation's holder is a plain string, which sales sets to the cart's ID. It's also why returned stock comes back under inventory's own `RestockId`, which sales makes from the return's ID.

The contexts talk in two ways. Starting and completing a checkout are direct calls from sales to inventory and payments. Returns, and selling a paid checkout's stock, are [choreography](processes.md): inventory and payments react to sales' integration events, and sales reacts to theirs. So `InventoryService` and `RefundService` depend on sales' `published` package, even though their domains still don't.

Whatever a context lets the others use goes in its `published` package, and that includes its integration events:

| Context | Publishes |
|---|---|
| Catalog | `ProductId`, and the shared kernel `Sku` and `ProductTranslations` |
| Inventory | `ReservationId`, `RestockId`, and `InventoryIntegrationEvent`: `StockRestocked` |
| Sales | `OrderId`, `ReturnId`, `CheckoutId`, and `SalesIntegrationEvent`: `SaleRecorded`, `CheckoutPaid`, `ReturnAccepted`, `RefundRequested` and `RefundIssued` |
| Payments | `PaymentsIntegrationEvent`: `RefundSucceeded` and `RefundRejected` |

Everything else in a context is its own, so it can change without the others noticing. Domain events, such as `OrderPlaced`, stay internal.

`Sku` and `ProductTranslations` are a shared kernel, published by the catalog, and so is `PhotoId`. An order keeps what was bought exactly as the catalog described it, in every language and with its main photo, so it uses the catalog's types instead of copying them. A copy would mean sales writing its own version of translated text, for very little gain. The cost is that if the catalog changes how it models text, orders change how they store it too, so both contexts have to agree to the change.

Payments is upstream of sales, and sales conforms to it. `PaymentProcessor` speaks the language of card processors' APIs, with authorizations, captures and refunds, and sales simply uses that language as it is.

## What enforces it

The rule `domain contexts use only what others publish` in `SourceRulesTest` reads every import in `commerce-core`'s domain packages. A context may import its own packages, the shared root (such as `Money`) and other contexts' `published` packages. Anything else fails the build. The rule has no list of exceptions. If another context needs something, you move it into the `published` package, and that move shows up in the file tree and in review.

However, the rule only covers the domain. Services still use other contexts' repositories directly: `CartService` reads the catalog and inventory, and `CheckoutService` coordinates all four contexts. Closing that gap would mean sales owning ports, such as "what's available", with adapters in infrastructure that call the other contexts. That's a translation layer for every call between contexts, so for now it's left as [#33 in the plan](../../PLAN.md#33-services-still-use-other-contexts-repositories).

[Checkout](checkout.md) shows how sales and inventory work together in practice.
