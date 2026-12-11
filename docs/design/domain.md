# Domain model

[← README](../../README.md)

The domain is where the business rules live, and it's the part of the code you'd most want to read first. Before we look at how it works, here are the things it models.

| Concept | What it models |
|---|---|
| `Cart` | A shopper's basket: the products they've chosen and how many of each, before they check out. |
| `InventoryItem` | The stock of one product: how many are on hand, how many are held for checkouts, and every change to those counts. |
| `Reservation` | Stock held for a holder until a time, which can be pinned while it's bought, then committed or released. Inventory doesn't know who the holder is or why it's held. |
| `Checkout` | A shopper buying a cart: the prices fixed when it started, and whether it's active, being paid for, completed or ended, and why. |
| `Order` | A completed purchase: what was bought, how many, and at what price, as it was at the time. |
| `Product` | Something the store sells: its SKU, its name and description in each language, its values for each attribute, and its price. |
| `Attribute` | Something products are described by and a shopper can narrow the list by, such as Color or Material, with its name in each language. |
| `ProductFamily` | Products that are versions of one thing, such as a dog lead in four colours, with the text for them together and the attributes they differ by. |
| `Showcase` | Products the shop puts in front of shoppers, in order, such as the ones its home page features. |

## Handling a command is separate from applying its event

Entities are immutable. When one changes, it doesn't hand back a new version of itself. It returns an event describing what happened, and that event is applied to work out the new state. Every aggregate, such as `Cart`, `InventoryItem` and `Product`, splits every change into two steps.

The first step handles a command. Methods such as `Cart.addItem`, `InventoryItem.receive` and `Product.update` are the commands. Each one checks the request and returns `Result<Event, Error>`: an event saying what happened, or an error saying why it can't. They don't change anything.

The second step applies the event. `applyEvent` takes an event and returns a new aggregate. It checks that the event belongs to this aggregate and that its sequence number is the next one, and throws if not.

So an aggregate only ever changes through events, and replaying a log uses exactly the same code as a live change. Splitting it this way also means the event has to carry everything the change needs, since applying it can't go back and look anything up.

## How aggregates are stored

Every aggregate is saved as its events in its topic, and the topic is the record of truth. Each aggregate's single writer also keeps it as it is, and every node has a copy, so nothing is loaded by replaying its events. [Kafka Streams](../infrastructure/kafka-streams.md) explains how a save works. What the copy holds depends on the aggregate:

| Aggregate | Stored as |
|---|---|
| `Cart` | Its current state and its events, with a copy of every cart in use on every node, listed by when each last changed |
| `Product` | Its events, its current state, and every version it has had, so `findVersion` reads a past version in one go. Every node has a copy |
| `InventoryItem` | One product's stock: its events, which are the product's ledger, and its current stock and holds, with a copy on every node |
| `Reservation` | Its current state, listed by when it expires while it's holding or held, with a copy on every node |
| `Order` | Its current state, listed newest first, with each return naming its order, with a copy on every node |
| `Checkout` | Its current state, listed under its cart while it's open, by when it expires while it's active, and among those being paid for, with a copy on every node |
| `Attribute` | Its current state, with a copy of every attribute on every node, listed by when it was created. Its events are in the `attributes` topic |
| `ProductFamily` | Its current state, with a copy on every node, and its events are in the `product-families` topic |
| `Showcase` | Its current state, with a copy on every node, found by its name, and its events are in the `showcases` topic |

A cart is read on every request, so it's kept as it is. Its writer applies each event as it's saved, and every node's copy has the cart after it, so a read replays nothing. The cart's events are kept beside it, for `findEvents`.

The other aggregates keep their current state as well, so reading them doesn't replay anything. Products and stock keep their events too, each under its aggregate and sequence number, for the things that need history in a hurry: a product's past versions, and the stock ledger. The admin's log of an entity, which comes next, needs history too, but it isn't in a hurry, so it reads the topics instead of a copy. The sales are rebuilt from sales' own log, as [Events](events.md) explains.

You might worry about `findEvents` returning a list. Lists that can grow without limit, such as all carts or all orders, come in pages. But `findEvents` reads one aggregate's events, and those only grow with that one aggregate's life, not with the business. Here's how each kind keeps its list short:

| Aggregate | What reads its events | What keeps that short |
|---|---|---|
| `Product` | The admin's product history | It's read a page at a time, newest first, and each page starts from the kept version before its oldest edit |
| `InventoryItem` | Nothing outside the repository's tests | Its current state is kept, so its ledger, which grows with every sale, is never replayed |

A cart shows each item's product as it was when the shopper added it, so they can see what's changed since. That means reading a past version of every product that has changed, every time the cart is read. Rebuilding it from the product's events would replay its whole history, so a cart of 20 products that are edited often would replay 20 histories on each read. So the repository keeps a copy of every version, under the same key as the event that made it, and `findVersion` reads that one value. It costs a copy of the product for each edit, which is cheap next to a shopper's wait, since products are edited far less often than carts are read.

The admin's history of a product shows what each edit changed from the version before. It comes a page at a time, newest first, and a page reads only its own events. It applies them to the kept version before its oldest, so it knows what that edit changed too, and an old page costs no more to read than the latest.

Lists are read a page at a time. `OrderRepository.findPage` returns a `Page` that starts after a given place, an `OrderCursor`, instead of every order. The repository keeps the orders' places in a list that sorts newest first, as a database would keep an index. Products are listed by name in each language, which is a different shape from how the catalog keeps them, so their pages come from the [product search](search.md) instead.

## An entity's log

Every aggregate is its events, and the clearest way to see that is to look at them. Say a shopper tells you their order came to the wrong total. You can open the order, see `OrderPlaced` and each return after it, and then click any of them to see the order exactly as it was straight after that event. Follow the order's cart from there, and you can watch the cart fill up, item by item.

`EntityHistoryService` gives this for products, attributes, product families, showcases, carts, checkouts, orders and reservations. An `EntityRef` names one, as its kind with its own typed ID, and every `when` over the kinds is exhaustive. `findEvents` gives a page of its events, newest first, and `findVersion` gives the entity at one version as an `EntityVersionView`, rebuilt with the aggregate's `replay`. That runs the same `applyEvent` as a live change, so what you see at a version is what the application saw.

The events come from the topics, through `EntityEvents`, rather than from the repositories' copies. This is a tool for looking into one entity when something seems wrong, so it can afford to be slow, and keeping a copy of every checkout's and order's events just for it would make every node's copy grow with the business for nothing. `TopicEntityEvents` reads the stream the entity's ID goes to, from the start, and keeps the records with its key, since a topic can't be read by key. Every request reads it again, so a long-lived shop's partitions make it slower, and that's the price.

Reading the topic shows what the copies have thrown away. An expired cart's events are removed from every node's copy, but its topic keeps them, so its log is still there. A cart that expires is removed rather than changed, so `Cart.replay` gives nothing at its `CartExpired`, and the page says nothing is left of it there. Stock isn't one of the kinds, since its ledger grows with every sale and a late version would replay all of it. The entity log page shows it, as [Frontend](frontend.md#entity-log) describes.

## Shoppers and their carts

Most visitors to a shop never sign in, but each still needs a cart of their own, and nobody else should be able to use it. So a cart belongs to a shopper. A `Shopper` is someone using the shop, and its `ShopperId` is the only thing the sales context knows about them. A shopper who hasn't signed in is anonymous, and their ID is a random one the server makes. A signed-in shopper's ID is the one the identity provider gives their account, as [Identity and sessions](identity.md) explains. A cart belongs to a shopper whichever way they proved who they are. The one thing a shopper records about it is whether they signed in, since that decides whether they're kept once their cart has gone, as [Shoppers leave](#shoppers-leave) explains.

The shopper is found from their session, which the server keeps in a cookie, as [Identity and sessions](identity.md#sessions-are-sealed-cookies) explains. A visitor who only browses has no session at all. Their first item makes their cart, and that's when they become a shopper.

A shopper has one cart at a time, and the cart is found from the shopper rather than by its ID. That's a rule across two aggregates, and only an aggregate can keep a rule. So `Shopper` holds the ID of the cart they're using, and its version is what stops two carts being given to one shopper at once. `Cart` records its `owner` too, when it's made, so a cart knows whose it is without asking.

Making a cart is a process of two saves, as anything that spans aggregates is here. `CartService.createCart` makes a new cart the shopper's, with `ShopperCreated` for their first cart or `ShopperCartChanged` after theirs expired, and then saves the cart. Say a shopper presses "Add to cart" in two tabs at once. Only one request can change the shopper at their version, and the other is refused before it saves anything. The shopper goes first because it's the save that can refuse, so a refused request leaves nothing behind. If the cart's own save then fails, the shopper names a cart that doesn't exist, which reads the same as one that expired, and their next request makes another. A shopper who has a cart and asks for one gets the one they have.

Checkouts don't need an owner of their own. A checkout knows its cart, and the cart its owner, so completing or cancelling one checks that its cart is the shopper's. Another shopper's is refused as not found, so nobody can learn which checkouts exist.

## Signing in with a cart

Say a visitor fills a cart, then signs in. The cart they filled belongs to an anonymous shopper, and their account is another shopper, who may have a cart of their own from last week. Nobody wants to lose either. So `CartService.moveCart` moves the anonymous cart to the account, as a process of saves, each of which can be tried again.

The cart moves first, with `CartOwnerChanged`. A checkout holding it doesn't stop that, since its items don't change, and the checkout moves with it, since a checkout is its cart's owner's. So a shopper who signs in halfway through paying can still finish. Then the account's shopper is given the cart. An account with no cart, or whose cart expired, simply takes it, with `ShopperCreated` or `ShopperCartChanged`. An account with a cart gets `ShopperCartReceived`, and the shopper then has two for a while: the one they're using, and one waiting to be merged into it. If only the moved cart is held by a checkout, it's the one they use, and the account's waits, so the shopper still sees their checkout.

Merging never changes a cart that a checkout holds. A held cart's items are what the checkout is buying, and a merge would change them under it. So the waiting cart is merged when the shopper next uses their cart, once no checkout holds either, the way an ended checkout lets go of its cart when the cart is next used, so nothing has to watch for checkouts to end. If the checkout completed, its cart is empty by then, so merging it changes nothing, and the other cart's items are what's left. If it was cancelled or expired, both carts' items end up together.

A merge is three saves. `CartItemsMerged` adds the waiting cart's items to the shopper's cart, adding quantities for a product both have, up to `Cart.MAX_QUANTITY`, and keeping the version the shopper's cart records, so the changes shown are still the ones since they added it. `CartMerged` then removes the waiting cart, as an expiry would, and `ShopperCartMerged` says it no longer waits. A merge that stops after the first save would add the items again if it simply started over, so the cart remembers the carts merged into it, as `mergedFrom`, and `Cart.merge` refuses one it has merged already, which the service takes as done. A merge that fails is reported and left for the shopper's next request, so it never stops a shopper using their cart.

Signing out goes the other way only in part. A shopper who signs out becomes a visitor with no session, and their cart stays with their account, where signing in again finds it.

## How carts expire

Anyone can make a cart, and most shoppers never come back to theirs. Left alone, carts would pile up in every node's copy for good. So a cart that no one has changed for 30 days (`Cart.EXPIRES_AFTER`) expires. `Cart` knows when its latest event happened, as `updatedAt`, and `Cart.expire` refuses with `CartNotExpired` until the time is up. A checkout holding the cart keeps it too, since the shopper is still using it. A sweep, `CartService.expireCarts`, runs once an hour and records `CartExpired` for each cart that's due. A cart can sit for 30 days, so it doesn't matter if one is reaped up to an hour late, and the sweep doesn't keep reading the index for nothing. Carts are listed by when they last changed, so the sweep only reads carts that have been left long enough, a page at a time. A cart a shopper changes after the sweep read it has a newer version, so its expiry conflicts and it's passed over.

An expired cart is gone. When `CartExpired` is saved, the cart, its place in the list and its events are taken out of every node's copy, and only that its ID was used is kept. That's there so the ID can't be used for a new cart, and a save of any other event for it is `CartNotFound`. A signed-in shopper still names the expired cart, so they have none, and their next item makes them a new one. An anonymous shopper leaves with it, as the next section explains.

The carts topic still keeps the expired cart's events, as every topic keeps everything, and [Kafka](../infrastructure/kafka.md#what-a-topic-keeps) explains why one cart's can't be dropped. So the copy stays the size of the carts in use, while the topic grows with every cart ever made, which is also why an expired cart's [log](#an-entitys-log) can still be read.

## Shoppers leave

Expiring carts keeps the copy the size of the carts in use, but every cart has a shopper, and most visitors who add something never come back. Their shoppers would pile up in every node's copy just as the carts would have. Each is small, an ID and a cart's ID, but it's one for every visitor for good.

So an anonymous shopper whose cart has gone leaves. When the sweep expires a cart, `Shopper.leave` gives `ShopperLeft` for its owner, which removes them as `CartExpired` removes the cart: out of every node's copy, keeping only that their ID was used. That's fine for an anonymous shopper, whose ID is random and never made again. It's two saves, the cart and then the shopper. A shopper who's had another cart since, such as one who signed in and moved theirs, is refused with `NotTheirCart` and stays, and one who can't be saved is reported and left. Signing in with a cart has the anonymous shopper leave too, once the cart has moved, since their session is replaced and nothing will find them again.

Both saves can fail on their own, though, and a node can stop between them. Then the cart is gone and the shopper isn't, and nothing about the cart is left to try again from. So the sweep also reads shoppers. Anonymous shoppers are listed by when they last changed, as carts are, and an anonymous shopper only changes when they get a new cart, so one whose cart has expired has always gone unchanged for 30 days too (`Shopper.isDueAt`). After expiring carts, the sweep reads the shoppers that are due, a page at a time, and has each one whose cart has gone leave, reporting how many as `ShoppersLeft`. One whose cart is still there stays, and that includes a cart that moved when they signed in: a sign-in that stopped part way finds the cart through them when it's tried again, so they stay until the cart has gone from the account too, by expiring or being merged. The cost is that an anonymous shopper who keeps using a cart they've had for more than 30 days is read again on every sweep, which is bounded by the carts in use.

A signed-in shopper is kept. Their ID is their account's, which comes back, and a removed ID can't be used again, so removing them would lock the account out of ever having a cart. `ShopperCreated` records whether the shopper signed in, from their session, and `Shopper.leave` refuses one who did with `ShopperSignedIn`. Signed-in shoppers only grow with the accounts that have shopped, which is bounded by real people rather than by every visitor. Removing every shopper and letting a removed ID be made again was the alternative, but the topology would need an exception for shoppers, and a shopper's events would start again at 0. The cost of keeping them is that the domain knows which kind of shopper it has.

An anonymous session can outlive its shopper, though. A shopper's session starts again with every cart request, reading included, while a cart only lasts 30 days from its last change. So a shopper who keeps looking at their cart without changing it can find that their cart expired and they left, while their session still names them. Their ID can't be made again, so making a cart is refused with `ShopperRemoved`, which the repository reports rather than `ShopperAlreadyExists`, and `POST /cart` starts them a fresh anonymous session and makes their cart there. No cart has been saved by then, and `CartService` doesn't report the refusal as an error, since it's a path every long session can take and the route recovers from it. The sweep can also remove them while their request is making a cart, after it found them. Saving their new cart to them then finds no shopper, and `CartService` refuses that as `ShopperRemoved` too, since a shopper it found and can't save to has left. They've lost the cart either way, since it expired.

## Objects are always valid

There is an antipattern called "Stringly Typed". It's also known as "primitive obsession". This antipattern occurs when a primitive type like a string is used to represent a more complex value. You can see this pattern in programs when arguments passed from the outer layer of a program, for example, from user input, into the inner layers. Assuming that the programmer did their due diligence and checked the arguments for every function call, this creates a lot of duplicate code. With duplicate code comes the possibility of a programming error. One way of reducing the duplicated code would be some kind of validation function which is called before operating on the value. This is better, but then that function must be called every time you want to operate on the value. An even better way to accomplish this is to create a type to represent the value. This not only makes the meaning of the value self-describing, but it offers a way to ensure that the value it describes is valid.

How many times have you seen the same check repeated in three layers, because nobody was sure whether the value had been checked yet? Here, no domain object can be created in an invalid state, or made invalid by its methods. So code that's given an object can assume it's valid, and never checks again.

Value objects such as `Money`, `Sku`, `ProductText` and `ProductTranslations` have private constructors and a validating `of` or `parse` that returns a `Result`.

Aggregates have private constructors too, so they can only be created through `create` and their events. `@ConsistentCopyVisibility` stops `copy` from getting around this. Creation events such as `CartCreated` and `ProductCreated` have a private primary constructor that fixes their sequence number at 0.

`init` blocks enforce constructor invariants, such as `reserved in 0..onHand`, or a `Reservation` or `Checkout` being non-empty with no product repeated.

Where a path is safe, it's a type. A value that can't fail has a factory that returns it directly, such as `Money.zero`. A cart held by a checkout is reached through `Cart.heldBy`, whose `HeldCart` methods can't fail. A checkout being paid for is reached through `Checkout.completing`, whose `complete` and `abandon` can't fail.

`Sku` is a small example. Nothing else needs to know what a valid SKU looks like, but anything holding a `Sku` knows it's valid:

```kotlin
@JvmInline
value class Sku private constructor(val value: String) : Comparable<Sku> {
    override fun toString() = value

    override fun compareTo(other: Sku): Int = value.compareTo(other.value)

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

## Typed IDs

Nearly everything in the shop is found by a UUID, and one UUID looks just like another. If every ID were a plain `Uuid`, nothing would stop us from calling `addItem(productId, cartId, quantity)` with the two swapped, and the mistake would only show up later as a cart that can't be found. So each aggregate has an ID type of its own, such as `CartId`, `ProductId` or `CheckoutId`, and the compiler refuses a `ProductId` where a `CartId` is expected. They're inline value classes, so at runtime they're still just a `Uuid` and cost nothing. Each one's companion extends `IdFactory`, which gives it `random()` for a new ID and `of(string)` for one read from a request. `of` returns a `Result`, so a malformed ID in a URL is refused at the edge like any other bad input.

## Validation

Each rule is a function in the `validation` package, such as `maxLength` or `required`, that returns a `Result` with a `ValidationError`. For objects with several fields, `collect` runs every check and reports every error, so a form can mark every wrong field at once:

```kotlin
fun create(
    id: ProductId,
    sku: String,
    texts: Map<String, ProductTextInput>,
    attributes: Map<AttributeId, List<String>>,
    price: BigDecimal,
    createdAt: Instant
): Result<ProductCreated, List<ValidationError>> =
    collect(
        Product::sku.field(Sku.of(sku)),
        Product::translations.field(ProductTranslations.parse(texts).asOneError()),
        Product::attributes.field(ProductAttributes.parse(attributes).asOneError()),
        Product::price.field(Money.of(price, USD))
    ) { validSku, translations, validAttributes, money ->
        ProductCreated(
            productId = id,
            createdAt,
            sku = validSku,
            translations,
            attributes = validAttributes,
            price = money
        )
    }
```

`field` wraps an error in `FieldInvalid` to say which field it's about. It starts from a `KProperty` instead of a string, so renaming the property can't break it, and the check has to be of the property's type. A plain function taking both, such as `field(Product::sku, check)`, couldn't promise that: Kotlin would widen the two types to one they share, so a check of the wrong type would compile and fail somewhere less clear. Getting `Product::sku.field` first fixes its type before the check is seen. Fields nest, so an error in the Spanish name sits under `translations`, then `es`, then `name`, and the API reports it as `translations.es.name`.

## Time is passed in

Domain methods take an `Instant` and never read the clock themselves, so they stay pure and easy to test. `now()` in `service/Clock.kt` is the only place that reads the system clock, and services take it as an injected `clock`. That's what lets a test say "it's now 10 minutes later" and check that a checkout has expired.

## Products, prices and languages

Prices are `Money` in USD, held to the currency's decimal places and never floating point. They have no upper limit. Over the wire, money is a decimal string, such as `{"amount":"30.00","currency":"USD"}`.

A cart always shows current prices. Starting a checkout fixes them for as long as the checkout lasts, as [Checkout](checkout.md#prices-are-fixed-when-a-checkout-starts) explains.

Names and descriptions are translated. Every product must have the default language, `en`, and each translation needs both a name and a description. A translation's language tag is read strictly. A malformed tag is reported as one of the product's problems, not quietly trimmed, and tags that mean the same locale, such as `es-MX` and `es-mx`, are reported as duplicates.

A SKU can't change, and products can't be deleted. SKUs compare by their characters' codes, the same in every language, which is how the product lists break a tie between two products with the same name.

Edits are versioned. The admin sends the version it read, and a stale save is refused with `ProductVersionConflict`, so it can't overwrite someone else's change.

Every version of a product can be seen. `Product.versions(events)` gives the product as it was after each of its events, using the same `applyEvent` as a live change, and `Product.replay` is the last of them. `AdminService.findProductHistory` pairs each version with `changesSince` the one before, a page at a time, newest first, and the admin page shows that as the product's history. The events are the history, and the kept versions only let a page start part way through it.

Orders keep every translation as it was when they were placed. If a product is renamed next year, last year's orders still say what the customer actually bought. Each line keeps the product's main photo the same way, as a `PhotoId`, or none if it had none. A photo is never deleted, so the line can always show it, even after the product's photos have changed.

Orders change only through returns. An `Order` has a version and applies `ReturnStarted`, `ReturnRestocked`, `ReturnRefunded` and `ReturnRefundFailed` like any aggregate, and its repository locks it optimistically. It records the payment's `captureId` when it's placed, so a refund can go back through it. [Returns](returns.md) has the details.

## Attributes

A shopper looking for a blue cotton bag can type "bag", but there's no word in a bag's name that says it's blue. So products can be described by attributes, such as Color or Material, and the shop's list can be narrowed by them, as [Product search](search.md#narrowing-by-attributes) explains.

An attribute is an aggregate of its own, `Attribute` in `domain.catalog.attribute`. It holds only its name in each language, in `AttributeNames`, which needs one in English, as a product's text does. `Attribute.create` and `rename` report a problem with a name under `names`, such as `names.es`. The values belong to each product. `Product.attributes` is a `ProductAttributes`, which maps each attribute's ID to the set of values the product has for it, so a bag can be both Cotton and Leather. `Product.create` and `update` take them with the text and price, and both events carry them.

Values aren't translated. An `AttributeValue` is trimmed and otherwise kept exactly as it was typed, so "Blue" and "blue" are two values, and a shopper reading in Spanish sees "Blue" too. Defining every value up front, with a name in each language, would make them translatable, but then an admin couldn't describe a new product without first adding its values somewhere else *(inferred)*. The admin page suggests the values products already have, which keeps the near misses rare.

A product names its attributes by ID, and the attributes are other aggregates, so `Product` can't check that they exist. `AdminService` does, before it saves, and refuses with `AttributesNotFound`. That's a check across aggregates without a lock, which would usually leave a gap: the attribute could go between the check and the save. But attributes, like products, can't be deleted, so one that exists when it's checked still exists when the product is saved.

A product's attributes are how it's found, not what a shopper is buying. So `changesSince` doesn't compare them, and a cart doesn't report that a lamp's Color changed from "Navy" to "Blue", which is almost always a fix to how it's described *(inferred)*.

## Product families

A dog lead that comes in four colours is four products, since each colour has its own SKU, price, stock and photos, and a cart has to name the one the shopper chose. But a shopper thinks of it as one lead. So there's an aggregate above the products that says which of them belong together, `ProductFamily` in `domain.catalog.family`.

A family has a name and description in each language, as `ProductTranslations`, and the attributes its products differ by, from one to `MAX_ATTRIBUTES`, such as Color and Size. `ProductFamilyCreated` carries both, and `updateText` changes the text with `ProductFamilyTextUpdated`. A product keeps a name of its own, such as "Dog Lead, Black", which renaming the family doesn't touch, since that could overwrite what an admin wrote.

Two products in a family can't both be the black one. That's a rule across products, which no product could check about the others. So the family lists its products itself, each as a `FamilyProduct` with its `VariantValues`, one value for each of the attributes. `addProduct` refuses values another product has with `DuplicateVariant`, and values for the wrong attributes with `VariantAttributesMismatch`. Every change is versioned, so of two admins adding a black lead at the same moment, one is refused.

The product's side is `Product.familyId`. `joinFamily` gives `ProductJoinedFamily`, which also sets the family's values among the product's attributes, so the two start out the same. A product only ever joins one family, and another is refused with `ProductInAnotherFamily`.

That makes putting a product in a family two saves, and `ProductFamilyService.addProduct` does the family's first, since it's the one that can refuse. A request that stops between them leaves a family listing a product that hasn't joined it. So a product counts as in a family only when both say so, which `ProductFamily.has` checks. Adding it again finishes the job: the family answers that it lists the product already, with no event, and the product joins. If the product joined another family in the meantime, it refuses, and the family stops listing it with `ProductFamilyProductRemoved`, which frees its values. Until somebody tries again, the values stay taken.

The shop's list shows a family as one listing, as [Listing a family once](search.md#listing-a-family-once) explains. Its products' pages offer a choice of them, as [Frontend](frontend.md) explains. An entity's log shows a family, as it does every aggregate.

An admin makes a family from a product, with "Make variants of this product". `ProductFamilyService.createFrom` gives the new family the product's text and lists the product first. If it stops once the family is made, the family is left with no products, which nobody sees, and trying again makes another. `addNewProduct` makes a new product for a family. The family is asked first whether it'd take the values, so a second black lead is refused before there's a product for it. Then the product is saved, listed and joins. If that stops after the product is saved, the product is sold on its own, and `addProductWithSku`, which adds any product that exists, finishes it.

A variant's values are in two places, the family's list and the product's own attributes, so editing one has to change both. `AdminService.updateProduct` gives the family the product's new values first, with `changeValues` and `ProductFamilyValuesChanged`, and then saves the product. The family can refuse, since another product may have those values, or the product may no longer have exactly one for each attribute, which is `VariantValuesMissing`. If it stops in between, the family has the new values and the product the old, until somebody saves the product's form again, which puts both at whatever the form has.

What a family's products differ by can change too. `changeAttributes` keeps the values it lists for the attributes that stay, and takes the rest from each product's own attributes. So to have hoodies differ by Size as well as Color, an admin first gives each hoodie its Size, and then adds Size to the family. Since the products have their values already, only the family is saved, with `ProductFamilyAttributesChanged`. Removing an attribute is refused if it's all that sets two products apart.

## Photos

A shop's list is far easier to scan with a picture of each product. But a photo is a file of up to a few megabytes, and that doesn't fit where the rest of a product lives. A product is saved as its events on the products topic, which is kept for good, and every node keeps a copy of each product's state. A photo inside an event would sit in the topic forever and in every node's memory. So a product holds only its photos' IDs, and the files are kept in a store of their own.

`Product.photos` is a list of `PhotoId`s in the order they show, and the first is the main one, which a list shows. A new product has none, since `ProductCreated` carries no photos, and every photo is added once the product exists. Three commands change it, each with an event of its own. `addPhoto` puts one after the others with `ProductPhotoAdded`, `removePhoto` takes one out with `ProductPhotoRemoved`, and `reorderPhotos` gives a new order with `ProductPhotosReordered`, which must hold each of the photos once. A product has at most eight, `MAX_PHOTOS`, and can't have the same one twice. As with `update`, reordering them into the order they're in already gives no event. Changes to photos are versioned like any edit, so two admins rearranging the same product can't undo each other.

The file is a `Photo`, in `domain.catalog.photo`. Its ID, `PhotoId`, is in `domain.catalog.published`, since an order keeps one too. `Photo.of` accepts only a JPEG, PNG or WebP of at most 5 MB, and it judges the type by the file's first bytes rather than by what the upload says it is, which a browser guesses from the file's name. A photo never changes. Showing another picture means adding another photo and removing the old one, so an ID always means the same file, and a browser can keep it for good.

Uploading a photo and adding it are separate steps. `PhotoService.upload` checks a file and keeps it in the `PhotoStore` under a new ID, and then the admin adds that ID to a product with `AdminService.addPhoto`. A product can't check that a photo exists, any more than it can an attribute, so the service asks the store first and refuses one that was never uploaded with `PhotosNotFound`. Photos are never deleted, so one that's there when it's checked is still there when the product is saved. Removing a photo from a product leaves its file, since an earlier version of the product, which the entity log shows, still names it. An upload that no product ever adds stays in the store too, which is [#82 in the plan](../../PLAN.md#82-a-photo-thats-uploaded-but-never-added-stays-in-the-store).

A photo carries no text. Its alt text is the product's name in the reader's language, which the API adds, so it's translated with the name. Like attributes, photos aren't compared by `changesSince`, since they're how a product is shown rather than what a shopper is buying.

The `PhotoStore` port only saves a photo under its ID, finds it, and says whether it's there. Unlike the search, the files can't be built again from the topics, so the store keeps them for good. [SeaweedFS](../infrastructure/seaweedfs.md) explains where.

The seeded products get pictures too, drawn as placeholders or generated, as [Seeded photos](../operating/cluster.md#seeded-photos) explains.

## Showcases

A real shop's home page opens with a few products it wants you to see, and an admin picks which, and in what order. You could put a "featured" flag on each product. But a flag can't say which comes first, and a limit on how many are featured would be a rule across every product, which is the kind of check this project avoids. So the featured products are an aggregate of their own.

A `Showcase`, in `domain.catalog.showcase`, is a named, ordered list of product IDs, at most eight, `MAX_PRODUCTS`, with no product twice. Its commands mirror a product's photos. `addProduct` puts one after the others with `ShowcaseProductAdded`, `removeProduct` takes one out with `ShowcaseProductRemoved`, and `reorder` gives a new order with `ShowcaseProductsReordered`, which must hold each of them once. Reordering into the order they're in already gives no event. Every change is versioned, so two admins rearranging the home page can't undo each other.

`Showcase.create` takes the products it starts with, and `ShowcaseCreated` carries them. Seeding is why. The seed creates the home page's showcase with its featured products, and a seed that stops part way is finished by the next one, as [Seed data](http-api.md#seed-data) explains. If the products were added one at a time after it was created, a seed that stopped in between would leave a showcase holding some of them, and the next seed couldn't tell that from one an admin had changed. In one event, it's either whole or not there.

A showcase is found by its name, a `ShowcaseName`, which goes in its URL, so it's lowercase words joined by hyphens. There's one for now, `ShowcaseName.HOME`, but names leave room for more, such as one for a season. Each name is unique, as each SKU is: `ShowcaseRepository.newId` makes a showcase's ID go to its name's partition, so the one task that sees every showcase with that name refuses a second as `DuplicateShowcaseName`.

`ShowcaseService` checks that a product exists before adding it, since a showcase can't, and refuses one that doesn't with `ProductNotFound`. Products are never deleted, so one that's there when it's checked is still there when the showcase is saved, and a showcase never names a product that's gone. `findShowcase` returns a `ShowcaseView`, with each product as the shop shows it and how many are available, in the showcase's order. A change to a showcase that doesn't exist is refused as `ShowcaseNotFound`, rather than creating it, so every change has a version to check.

## What changed since it was added

Say a shopper puts a jacket in their cart at $45 and comes back two days later. In the meantime the price has dropped to $39. It would be nice to tell them. To do that, a cart item records the version of its product when it was added, on `CartItemAdded`. Changing the quantity keeps that version, while removing the item and adding it again records the new one. So a cart can show the shopper what's different about a product since they chose it.

Any past version can be loaded. `ProductRepository.findVersion(id, version)` reads the copy the repository kept of that version, which it made by applying each event with the same code that applies a live change, as [How aggregates are stored](#how-aggregates-are-stored) explains. Products and their events are never deleted, so a version a cart recorded is always there, and a missing one means there's a bug.

Changes are worked out when they're read, and never stored. `Product.changesSince(earlier)` compares the two versions' values and returns a `ProductChange`: `PriceChanged` or `TranslationsChanged`. Because it compares values and not events, an edit that changed nothing isn't reported. In fact such an edit isn't even recorded, since `Product.update` gives no event for it.

The domain doesn't pick a language. `TranslationsChanged` holds every translation from both versions, and the API only reports a name or description as changed if it differs in the reader's language.

A checkout's prices count as the current ones. While a checkout holds the cart, `CartService` passes the price it fixed to `changesSince`. So a price change made after the checkout started isn't shown, because the shopper won't be paying it. Once the checkout ends, the cart is compared with current prices again.

The shopper can dismiss what changed. `CartService.acknowledgeChanges` calls `Cart.changeProductVersion`, which records a later version on the item with `CartItemProductVersionChanged`, so only changes made after that are shown. The cart only knows that the item's version changed, and it's the service that gives that change its meaning. It records the version the shopper was shown, not the latest one, so a change made while they were reading still shows up afterwards. The cart refuses a version that isn't later than the one it holds with `ProductVersionNotNewer`, so the event always changes something. `CartService` refuses a version the product hasn't reached with `ProductVersionNotFound`, since the cart has no way to know the product's versions. Like any change to an item, it's refused while a checkout holds the cart.

Dismissing doesn't fix a price. The recorded version only decides what's shown. Checkout still charges the current price, and a later edit shows up as a new change.

The recorded version can be one behind. The service reads the product before the cart is saved, so an edit in between leaves an older version on the cart. The shopper may then be shown a change they've already seen, but never fewer changes than happened. Nothing locks against this, since the worst case is harmless.

## Stock

Each product's stock is its own aggregate, `InventoryItem`, and every change is an event on that product's ledger. A product holds stock for each reservation separately, as a `Hold` with its quantity, when it runs out, and whether it's pinned:

```
available at a time = onHand − every hold that's pinned or hasn't run out by then
```

| Event | `onHand` | Holds |
|---|---|---|
| `StockReceived`, `StockReturned` | + quantity | |
| `StockRemoved` | − quantity | |
| `StockReserved` | | adds a hold until `expiresAt` |
| `StockPinned`, `StockUnpinned` | | the hold stops, or starts again, running out |
| `StockReleased` | | removes the hold |
| `StockCommitted` | − quantity | removes the pinned hold, which is sold |

A hold runs out on its own. Expiry is logical first. Once its time has passed, a hold that isn't pinned stops counting against what's available, so its stock can be held for someone else or removed. It stays among the product's holds until something releases it, but it can't be pinned or sold any more. Nothing has to fire on time for stock to come back.

Pinning has a subtle race. A pin carries the time its request read the clock, and that's before the pin reaches the product. In between, the hold may have run out and its stock been held for someone else. If the product trusted the pin's time, it could sell the same unit twice. So the product keeps `updatedAt`, the latest time any of its events happened, and refuses to pin a hold that had run out by then, even if the pin's own time is earlier.

This doesn't order events, since their sequence numbers do that. It compares the hold with the same times the product used when it gave stock away. That way, clocks that differ between nodes can only make it refuse a pin too soon, never sell stock twice. When a pin is refused, `Inventory.pin` unpins whatever it already pinned and releases the reservation as expired, and the checkout is refused as expired. Replaying a `StockPinned` only checks the rule that matters, which is that pinned and live holds never come to more than is on hand.

## Reservations are a process across products

A cart can hold several products, and each product is its own aggregate. A save can only hold one aggregate's change, so holding stock for the whole cart can't be one change. Instead, a `Reservation` is a small aggregate of its own, on the `reservations` topic, that records how far each step has got, and `service.inventory.Inventory` runs the steps:

| Step | Recorded on the reservation | Then each product |
|---|---|---|
| Reserve | `ReservationRequested` (`Holding`), and `ReservationHeld` (`Active`) once every product holds its part | Holds its line, every product at once. If one is short, the holds taken are released and the reservation is `Released` |
| Pin, before paying | `ReservationPinned` | Pins its hold, every product at once, so it can't run out while it's bought. If one has run out, the pins are undone and the reservation is released as expired |
| Unpin, after a payment that failed | `ReservationUnpinned` | Unpins its hold |
| Commit, once paid | `ReservationCommitted`, last | Sells its pinned hold |
| Release, or expire | `ReservationReleased` with its reason | Releases its hold |

Each step is recorded on the reservation first, so a step that stopped partway can be found and finished. Committing is the exception. It records the reservation last, so it's repeated until it's done.

Every product's part can be repeated. Holding for the same reservation again, or releasing or selling a hold that's already gone, does nothing.

The products are held and pinned at once, since each is its own aggregate and every save waits for a round trip to its writer, so a checkout of three products waits for one round trip where it would wait for three. There's a price. Two checkouts that both want the last of the same two products can each hold one and come up short on the other, so both are refused, where one after the other, in the same order, one of them would have had both. Each shopper can try again, and the race needs two carts after the last units of the same products at the same moment *(inferred: not seen)*.

A crash partway through doesn't strand stock for long. Each hold runs out at the reservation's time, and the sweep releases reservations that are due, including one that stopped while `Holding`.

A holder may only have one open reservation, and no single reservation can check that. So a holder's reservations all go to one writer, which notes each holder's latest reservation, and refuses a new one while that one is open, the same way a product whose SKU is taken is refused. A pinned reservation is being bought, so it doesn't count. [Kafka Streams](../infrastructure/kafka-streams.md#keys-kept-in-one-partition) explains how.

Returns put stock back product by product under the restock ID, skipping any product that already took its part back. They record `StockRestocked` once at the end, in the `inventory` topic, which is also what tells sales. A return that stopped partway finishes when it's tried again.

Admins change stock by an amount. An admin receives or removes a quantity and never sets a total. Imagine an admin opens the stock form, sees 20 units, goes to lunch, and comes back to set it to 25 after a delivery of 5. Meanwhile, three units sold. Setting a total would quietly erase those sales. Adding 5 can't lose anything, and an amount is what the ledger records anyway.

Only available stock can be removed, so a checkout always gets what it holds. Stock whose hold has run out counts as available, and asking for too much returns `InsufficientStock`. Removing stock that's sitting in someone's cart is allowed, because a cart holds nothing. Checkout reports the shortage when it happens.
