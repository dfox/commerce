# Bounded contexts

[← README](../README.md)

The domain is split into bounded contexts: parts that each have their own model and language, and that change for their own reasons. Each keeps to what the context map below allows from the others, and `SourceRulesTest` checks it.

## The contexts

| Context | Domain packages | What it knows |
|---|---|---|
| **Catalog** | `catalog.product`, `catalog.published` | What the store sells: SKUs, names and descriptions in each language, and prices, with every version |
| **Inventory** | `inventory`, `inventory.published` | How much of each product is on hand and held. A `Reservation` holds stock for an opaque holder until a time, and returned stock comes back under a `RestockId`. It knows nothing about carts, checkouts, prices or orders. |
| **Sales** | `sales.cart`, `sales.checkout`, `sales.order` | Shopping, buying and returning: carts, the `Checkout` that fixes prices and decides whether a purchase can go ahead, and orders with their returns |
| **Payments** | `payments` | Taking and refunding money, in the language of card processors' APIs |

Each context is a package under `domain`, and the same names group `service` and `infrastructure`, such as `service.sales.checkout` and `infrastructure.sales.checkout`. Reporting, such as revenue and product sales, is a read side built from sales' events, in `service.reporting` and `infrastructure.reporting`. `AdminService` serves the admin page across contexts, so it's in `service.backoffice` rather than in any one of them. Dead letters, in `domain.operations.deadletter`, are about running the application rather than the business, so operations isn't a context either, and no context depends on it. See [Dead letters](processes.md#dead-letters).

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

- **Inventory's and the catalog's domains don't depend on sales at all**, not even its IDs. That's why a reservation's holder is a plain string, which sales sets to the cart's ID, and why returned stock comes back under inventory's own `RestockId`, which sales makes from the return's ID.
- **Contexts react to each other's integration events.** Starting and completing a checkout are calls from sales to inventory and payments. Returns, and selling a paid checkout's stock, are [choreography](processes.md): inventory and payments react to sales' events, and sales reacts to theirs. So `InventoryService` and `RefundService` depend on sales' `published` package. Their domains still don't.
- **What a context lets others use is in its `published` package**, and that includes its integration events:

  | Context | Publishes |
  |---|---|
  | Catalog | `ProductId`, and the shared kernel `Sku` and `ProductTranslations` |
  | Inventory | `ReservationId`, `RestockId`, and `InventoryIntegrationEvent`: `StockRestocked` |
  | Sales | `OrderId`, `ReturnId`, `CheckoutId`, and `SalesIntegrationEvent`: `SaleRecorded`, `CheckoutPaid`, `ReturnAccepted`, `RefundRequested` and `RefundIssued` |
  | Payments | `PaymentsIntegrationEvent`: `RefundSucceeded` and `RefundRejected` |

  Everything else in a context is its own, so it can change without the others noticing. Domain events, such as `OrderPlaced`, stay internal.
- **`Sku` and `ProductTranslations` are a shared kernel**, which the catalog publishes. An order keeps what was bought as the catalog described it, in every language, so it uses the catalog's types rather than copying them. Copying would mean sales re-implementing translated text, for little gain. The cost is that a change to how the catalog models text changes how orders store it, so both contexts have to agree to it.
- **Payments is upstream of sales, which conforms to it.** `PaymentProcessor` speaks the language of card processors' APIs, such as authorizations, captures and refunds, and sales uses that language as it is.

## What enforces it

`testDomainContextsUseOnlyWhatOthersPublish` in `SourceRulesTest` reads every import in `commerce-core`'s domain packages. A context may import its own packages, the shared root such as `Money`, and other contexts' `published` packages. Anything else fails the build. The rule has no list of exceptions: making something available to another context means moving it into the `published` package, which shows in the file tree and in review.

The rule only covers the domain. Services still use other contexts' repositories directly: `CartService` reads the catalog and inventory, and `CheckoutService` coordinates all four. Closing that would mean ports owned by sales, such as "what's available", with adapters in infrastructure that call the other contexts. That's a translation layer for every cross-context call, so it's left as [#33 in the plan](../PLAN.md#33-services-still-use-other-contexts-repositories).

[Checkout](checkout.md) explains how the two work together.
