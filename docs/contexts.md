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

Each context is a package under `domain`, and the same names group `service` and `infrastructure`, such as `service.sales.checkout` and `infrastructure.sales.checkout`. Reporting, such as revenue and product sales, is a read side built from sales' events, in `service.reporting` and `infrastructure.reporting`. `AdminService` serves the admin page across contexts, so it's in `service.backoffice` rather than in any one of them.

## The map

```
          Catalog                Inventory               Payments
              │                        │                       │
  ProductId,  │              ProductId │                       │ conformist:
  Sku, Product│                        │ ReservationId         │ sales speaks the
  Translations│                        │                       │ processor's language
  (shared     ▼                        ▼                       ▼
   kernel) ──────────────────────▶   Sales   ◀────────────────────
                                       │
                                       ▼ order events
                                   Reporting
```

- **Inventory and the catalog don't depend on sales at all**, not even its IDs. Sales calls them, and they don't know who's calling. That's why a reservation's holder is a plain string, which sales sets to the cart's ID, and why returned stock comes back under inventory's own `RestockId`, which sales makes from the return's ID.
- **What a context lets others use is in its `published` package.** The catalog publishes `ProductId`, `Sku` and `ProductTranslations`, and inventory publishes `ReservationId`. Sales publishes nothing yet, since nothing depends on it. Everything else in a context is its own, so it can change without the others noticing.
- **Sales refers to other contexts' things by ID**: `ProductId` and inventory's `ReservationId`.
- **`Sku` and `ProductTranslations` are a shared kernel**, which the catalog publishes. An order keeps what was bought as the catalog described it, in every language, so it uses the catalog's types rather than copying them. Copying would mean sales re-implementing translated text, for little gain. The cost is that a change to how the catalog models text changes how orders store it, so both contexts have to agree to it.
- **Payments is upstream of sales, which conforms to it.** `PaymentProcessor` speaks the language of card processors' APIs, such as authorizations, captures and refunds, and sales uses that language as it is.

## What enforces it

`testDomainContextsUseOnlyWhatOthersPublish` in `SourceRulesTest` reads every import in `commerce-core`'s domain packages. A context may import its own packages, the shared root such as `Money`, and other contexts' `published` packages. Anything else fails the build. The rule has no list of exceptions: making something available to another context means moving it into the `published` package, which shows in the file tree and in review.

The rule only covers the domain. Services still use other contexts' repositories directly: `CartService` reads the catalog and inventory, and `CheckoutService` coordinates all four. Closing that would mean ports owned by sales, such as "what's available", with adapters in infrastructure that call the other contexts. That's a translation layer for every cross-context call, so it's left as a [known gap](../README.md#bounded-contexts).

## What moved to make it hold

Before the split, inventory's `Reservation` was really the checkout: it held the prices the shopper would pay, the cart and its version, and the checkout's lifecycle, with `Completing` and release reasons such as `CART_CHANGED`. Now:

| What | Was | Is |
|---|---|---|
| Prices fixed at checkout | `ReservationLine.unitPrice` | `CheckoutLine.unitPrice` |
| Which cart, at which version | `Reservation.cartId`, `cartVersion` | `Checkout.cartId`, `cartVersion`. The reservation has an opaque `holder`. |
| Being paid for | `ReservationStatus.Completing` | `CheckoutStatus.Completing`, with the reservation `Pinned` |
| Why it ended | `ReleaseReason.CANCELLED`, `EXPIRED`, `CART_CHANGED` | `EndReason` on `CheckoutEnded`. Inventory only records `REQUESTED` or `EXPIRED`. |
| Returned stock | Keyed by `ReturnId` | Keyed by inventory's `RestockId` |

[Checkout](checkout.md) explains how the two now work together.
