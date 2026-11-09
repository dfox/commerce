# Bounded contexts

[← README](../README.md)

The domain is split into bounded contexts: parts that each have their own model and language, and that change for their own reasons. Each keeps to what the context map below allows from the others, and `SourceRulesTest` checks it.

## The contexts

| Context | Domain packages | What it knows |
|---|---|---|
| **Catalogue** | `product` | What the store sells: SKUs, names and descriptions in each language, and prices, with every version |
| **Inventory** | `inventory` | How much of each product is on hand and held. A `Reservation` holds stock for an opaque holder until a time, and returned stock comes back under a `RestockId`. It knows nothing about carts, checkouts, prices or orders. |
| **Sales** | `cart`, `checkout`, `order` | Shopping, buying and returning: carts, the `Checkout` that fixes prices and decides whether a purchase can go ahead, and orders with their returns |
| **Payments** | `payment` | Taking and refunding money, in the language of card processors' APIs |

Reporting, such as revenue and product sales, is a read side built from sales' events, in `service.sales` and `infrastructure.revenue`.

## The map

```
          Catalogue                Inventory               Payments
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

- **Inventory and the catalogue don't depend on sales at all**, not even its IDs. Sales calls them, and they don't know who's calling. That's why a reservation's holder is a plain string, which sales sets to the cart's ID, and why returned stock comes back under inventory's own `RestockId`, which sales makes from the return's ID.
- **Sales refers to other contexts' things by ID**: `ProductId` and inventory's `ReservationId`.
- **`Sku` and `ProductTranslations` are a shared kernel.** An order keeps what was bought as the catalogue described it, in every language, so it uses the catalogue's types rather than copying them. Copying would mean sales re-implementing translated text, for little gain. The cost is that a change to how the catalogue models text changes how orders store it, so both contexts have to agree to it.
- **Payments is upstream of sales, which conforms to it.** `PaymentProcessor` speaks the language of card processors' APIs, such as authorizations, captures and refunds, and sales uses that language as it is.

## What enforces it

`testDomainContextsUseOnlyWhatTheContextMapAllows` in `SourceRulesTest` reads every import in `commerce-core`'s domain packages. An import from another context's package fails the build, unless it's in `ALLOWED_ACROSS_CONTEXTS`, which lists what each context may use. A new exception means changing that list and this page together.

The rule only covers the domain. Services still use other contexts' repositories directly: `CartService` reads the catalogue and inventory, and `CheckoutService` coordinates all four. Closing that would mean ports owned by sales, such as "what's available", with adapters in infrastructure that call the other contexts. That's a translation layer for every cross-context call, so it's left as a [known gap](../README.md#bounded-contexts).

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
