# Domain model

[← README](../README.md)

| Concept | What it models |
|---|---|
| `Cart` | A shopper's basket: the products they've chosen and how many of each, before they check out. |
| `InventoryItem` | The stock of one product: how many are on hand, how many are held for checkouts, and every change to those counts. |
| `Reservation` | Stock held for a holder until a time, which can be pinned while it's bought, then committed or released. Inventory doesn't know who the holder is or why it's held. |
| `Checkout` | A shopper buying a cart: the prices fixed when it started, and whether it's active, being paid for, completed or ended, and why. |
| `Order` | A completed purchase: what was bought, how many, and at what price, as it was at the time. |
| `Product` | Something the store sells: its SKU, its name and description in each language, and its price. |

## Deciding is separate from applying

Entities are immutable. When one changes, it doesn't return a new version of itself. It returns an event describing what happened, and that event is applied to calculate the new state. `Cart`, `InventoryItem`, `Product` and `Order` split every change into two steps:

- **Decide:** methods such as `Cart.addItem`, `InventoryItem.receive` and `Product.update` check the request and return `Result<Event, Error>`. They don't change anything.
- **Apply:** `applyEvent` takes an event and returns a new aggregate. It checks that the event belongs to this aggregate and that its sequence number is the next one, and throws otherwise.

So an aggregate only ever changes through events, and replaying a log uses the same code as a live change. Separating events in this way also ensures that all of the data required for the state change is captured.

## How aggregates are stored

Every aggregate changes only through events, but the repositories keep them in different ways:

| Aggregate | Stored as |
|---|---|
| `Cart` | Its events only. A read rebuilds the cart from them, on top of a snapshot |
| `Product` | Its events and its current state, so any past version can be rebuilt with `findVersion` |
| `InventoryItem` | Its events, which are the stock ledger, and its current state |
| `Order` | Its events, in the order they were saved, and its current state |
| `Checkout` | Its current state only. Its events are copied to the `checkouts` topic, but the repository doesn't keep them |

- **Carts are fully event sourced.** A cart read finds the latest snapshot and replays only the events saved since. A periodic job, `CartService.updateSnapshots`, brings the snapshots up to date every 5 seconds, so a cart doesn't replay its whole history each time it's read. Reads are correct with an old snapshot, so a snapshot that fails to update is reported and tried again on the next run.
- **The others keep their current state as well**, so a read doesn't replay anything. Their events are kept for what needs the history: a product's past versions, the stock ledger, and rebuilding the sales from every order event.
- **An aggregate's events grow with its own life, not with the business.** A list of carts or orders can grow without limit, so it comes in pages, but `findEvents` reads one aggregate's events, which stay as many as that one aggregate's changes. That's why it still returns a list, and how each kind keeps it short:

  | Aggregate | What reads its events | What keeps that short |
  |---|---|---|
  | `Cart` | Every read | A snapshot, so only the events since are replayed |
  | `Product` | `findVersion`, once per cart item on each cart read, and the admin's product history | Nothing yet. A product has as many events as it's had edits, and both replay from its creation |
  | `InventoryItem` | Nothing outside the repository's tests | Its current state is kept, so its ledger, which grows with every sale, is never replayed |
  | `Order` | Nothing outside the repository's tests | An order changes only through returns |

  A product edited very often is the one that would grow, and the answer is the one carts have: a snapshot every so many versions, so a past version is rebuilt from the nearest snapshot before it rather than from the start. Paging the product history wouldn't help on its own, because building even the newest page needs every event before it. For now, a product's edits are few enough that replaying them is cheap *(inferred)*.
- **Lists are read a page at a time.** `ProductRepository.findPage` and `OrderRepository.findPage` return a `Page` that starts after a given place, a SKU or an `OrderCursor`, rather than every product or order. The in-memory repositories keep a sorted index for this, as a database would.
- **Checkouts keep nothing but their state**, because nothing reads a checkout's history yet. Its events still go to the `checkouts` topic, so the log and `/events` see every change.

## Objects are always valid

No domain object can be created in an invalid state, or made invalid by its methods. Code given an object can therefore assume its invariants hold.

- **Value objects** such as `Money`, `Sku`, `ProductText` and `ProductTranslations` have private constructors and a validating `of` or `parse` that returns a `Result`.
- **Aggregates** have private constructors, so they can only be created through `create` and their events. `@ConsistentCopyVisibility` stops `copy` from getting around this.
- **Creation events** such as `CartCreated` and `ProductCreated` have a private primary constructor that fixes their sequence number at 0.
- **`init` blocks** enforce constructor invariants, such as `reserved in 0..onHand`, and a `Reservation` or `Checkout` that's non-empty with no repeated product.
- **Safe paths are types.** Where a value can't fail, it has a factory that returns it directly, such as `Money.zero`. A cart held by a checkout is reached through `Cart.heldBy`, whose `HeldCart` methods can't fail, and a checkout being paid for through `Checkout.completing`, whose `complete` and `abandon` can't fail.

`Sku` is a small example. Nothing else needs to know the SKU format, but anything holding a `Sku` knows it's valid:

```kotlin
@JvmInline
value class Sku private constructor(val value: String) {
    override fun toString() = value

    companion object {
        const val MAX_LENGTH = 64

        private val FORMAT = Regex("\\S+")

        fun of(value: String): Result<Sku, ValidationError> =
            maxLength(value, MAX_LENGTH)
                .andThen { matches(value, FORMAT) }
                .map(::Sku)
    }
}
```

## Validation

Each rule is a function in the `validation` package, such as `maxLength` or `required`, that returns a `Result` with a `ValidationError`. For objects with several fields, `collect` runs every check and reports every error, so a form can mark every wrong field at once:

```kotlin
fun create(
    id: ProductId,
    sku: String,
    texts: Map<String, ProductTextInput>,
    price: BigDecimal,
    createdAt: Instant
): Result<ProductCreated, List<ValidationError>> =
    collect(
        field(Product::sku, Sku.of(sku)),
        field(Product::translations, ProductTranslations.parse(texts).asOneError()),
        field(Product::price, Money.of(price, USD))
    ) { validSku, translations, money ->
        ProductCreated(id, createdAt, validSku, translations, money)
    }
```

`field` wraps an error in `FieldInvalid` to say which field it's about, taking a `KProperty` rather than a string so a rename can't break it. Fields nest, so the Spanish name's error is under `translations`, then `es`, then `name`, and the API reports it as `translations.es.name`.

## Time is passed in

Domain methods take an `Instant` rather than reading the clock, so they stay pure and testable. `now()` in `service/Clock.kt` is the only place that reads the system clock, and services take it as an injected `clock`.

## Products, prices and languages

- **Prices** are `Money` in USD, held to the currency's decimal places and never floating point. They have no upper limit. Over the wire, money is a decimal string, such as `{"amount":"30.00","currency":"USD"}`.
- **A cart always shows current prices.** Starting a checkout fixes them for as long as the checkout lasts. See [Checkout](checkout.md#prices-are-fixed-when-a-checkout-starts).
- **Name and description are translated.** Every product must have the default language, `en`. Each translation needs both a name and a description. A translation's language tag is read strictly, so a malformed tag is reported as one of the product's problems rather than quietly trimmed, and tags that mean the same locale, such as `es-MX` and `es-mx`, are reported as duplicates.
- **A SKU can't change**, and products can't be deleted. SKUs sort by their characters' codes, which is the order the product lists are in, the same in every language.
- **An edit is versioned.** The admin sends the version it read, and a stale save is refused with `ProductVersionConflict` rather than overwriting someone else's change.
- **Every version can be seen.** `Product.versions(events)` gives the product as it was after each of its events, using the same `applyEvent` as a live change, and `Product.replay` is the last of them. `AdminService.findProductHistory` pairs each version with `changesSince` the one before, which the admin page shows as the product's history. Nothing extra is stored for this, because the events already are the history.
- **Orders keep every translation as it was** when they were placed, so a later rename can't rewrite past sales.
- **Orders change only through returns.** An `Order` has a version and applies `ReturnStarted`, `ReturnRestocked`, `ReturnRefunded` and `ReturnRefundFailed` like any aggregate, and its repository locks it optimistically. It records the payment's `captureId` when it's placed, so a refund can go back through it. See [Returns](returns.md).

## What changed since it was added

A cart item records the version of its product when it was added, on `CartItemAdded`. A change of quantity keeps that version, and removing the item and adding it again records the new one. So a cart can show the shopper what's different about a product since they chose it.

- **Any past version can be loaded.** `ProductRepository.findVersion(id, version)` rebuilds a product from its events with `Product.replay`, the same code that applies a live change. Products and their events are never deleted, so a version a cart recorded is always there, and a missing one is a bug.
- **Changes are worked out when they're read, not stored.** `Product.changesSince(earlier)` compares the two versions' values and returns a `ProductChange`: `PriceChanged` or `TranslationsChanged`. Comparing values rather than events means an edit that changed nothing isn't reported.
- **The domain doesn't pick a language.** `TranslationsChanged` holds every translation from both versions, and the API reports a name or description as changed only if it differs in the reader's language.
- **A checkout's prices count as the current ones.** While a checkout holds the cart, `CartService` passes the price it fixed to `changesSince`, so a price change made after the checkout started isn't shown, because the shopper won't pay it. Once the checkout ends, the cart is compared to current prices again.
- **The shopper can dismiss what changed.** `CartService.acknowledgeChanges` calls `Cart.changeProductVersion`, which records a later version on the item with `CartItemProductVersionChanged`, so only changes made after it are shown. The cart only knows that the item's version changed, and the service gives that change its meaning. It records the version the shopper was shown rather than the latest, so a change made while they were reading is still shown afterwards. The cart refuses a version that isn't later than the one it holds with `ProductVersionNotNewer`, so the event always changes something, and `CartService` refuses a version the product hasn't reached with `ProductVersionNotFound`, since the cart can't know the product's versions. Like any item change, it's refused while a checkout holds the cart.
- **Dismissing doesn't fix a price.** The recorded version only decides what's shown. Checkout still charges the current price, and a later edit shows a new change.
- **The recorded version can be one behind.** The service reads the product before the cart is saved, so an edit in between leaves an older version on the cart. The shopper is then shown a change they may already have seen, never fewer than happened. Nothing locks against this.

## Stock

Every stock change is an event on the product's ledger:

```
available = onHand − reserved
```

| Event | `onHand` | `reserved` |
|---|---|---|
| `StockReceived` | + quantity | |
| `StockRemoved` | − quantity | |
| `StockReserved` | | + quantity |
| `StockReleased` | | − quantity |
| `StockCommitted` | − quantity | − quantity |

**Admins change stock by an amount.** An admin receives or removes a quantity rather than setting a total. Setting a total from a form that's been open for a while would overwrite any sale made in the meantime, whereas an amount can't lose one, and it's what the ledger records anyway.

**Only available stock can be removed**, so a checkout always gets what it holds. `remove` releases due reservations first, and asking for too much returns `InsufficientStock`. Removing stock that's in someone's cart is allowed, because a cart holds nothing, and checkout then reports the shortage.


