package io.dfox.commerce.service.sales.cart

import com.github.michaelbull.result.*
import io.dfox.commerce.service.sales.cart.CartServiceError.CartExpiryFailed
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.sales.cart.CartServiceError.NoCart
import io.dfox.commerce.service.sales.cart.CartServiceError.ShopperRefused
import io.dfox.commerce.service.sales.cart.CartServiceError.InsufficientStock
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductVersionNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductsNotFound
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperRepository
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.*
import kotlinx.coroutines.CancellationException
import kotlin.time.Instant
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.cart.Cart.CartItem
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.findEvery
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.service.catalog.search.ListingCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.checkout.releaseEndedCheckout

/**
 * What a shopper does in the shop: finding products and filling a cart. A change to a cart is
 * checked against the stock available, though nothing is held until a checkout starts. Every error
 * a method returns is also reported to [serviceLog].
 *
 * @param cartRepository where carts are saved
 * @param shopperRepository the shoppers, through whom each request finds its cart
 * @param productRepository the catalog's products
 * @param productFamilyRepository the catalog's families, so a family is listed once
 * @param attributeRepository the catalog's attributes, which name the facets and a family's options
 * @param productSearch the read model that products are found through
 * @param inventory how many of each product are available
 * @param checkoutRepository the checkouts, for the prices one fixed and to let go of a cart whose
 * checkout has ended
 * @param serviceLog where errors and events are reported
 * @param clock the time, which tests set
 */
class CartService(
    private val cartRepository: CartRepository,
    private val shopperRepository: ShopperRepository,
    private val productRepository: ProductRepository,
    private val productFamilyRepository: ProductFamilyRepository,
    private val attributeRepository: AttributeRepository,
    private val productSearch: ProductSearch,
    private val inventory: Inventory,
    private val checkoutRepository: CheckoutRepository,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {

    private companion object {
        // Enough values of one attribute for a shopper to pick from, while a list of every one could grow without end
        const val VALUES_PER_FACET = 20
    }

    /**
     * Finds a page of the shop's list. A family is one listing, which shows its first product that
     * [filter] matches. The search can be a moment behind the catalog, but each listing is as the
     * catalog has it now.
     *
     * @param language the language whose names the list is in order of
     * @param query what the shopper typed, which matches every product if it's blank
     * @param filter the attribute values the shopper picked
     * @param after the place to start after, or null to start with the first
     * @return a page of [ListingView]s, with where the next page starts
     */
    suspend fun findListings(
        language: SortLanguage,
        query: ProductQuery = ProductQuery.EVERY,
        filter: ProductFilter = ProductFilter.NONE,
        after: ListingCursor? = null
    ): Page<ListingView, ListingCursor> {
        val found = productSearch.searchListings(
            query,
            filter,
            language,
            after,
            size = Page.SIZE
        )
        // One the search found that the catalog doesn't have is left out, as ProductSearch.findPage leaves it out
        val products = productRepository.findByIds(found.items.toSet())
        val families = productFamilyRepository.findByIds(products.values.mapNotNull { it.familyId }.toSet())
        val members = productRepository.findByIds(families.values.flatMap { family -> family.products.map { it.productId } }.toSet())
        val attributes = attributeRepository.findByIds(families.values.flatMap { it.attributes }.toSet())
        val availability = findAvailability(products.keys + members.keys)

        val listings = found.items.mapNotNull { products[it] }.map { product ->
            val family = product.familyId?.let { families[it] }?.takeIf { it.has(product) }
            if (family == null) {
                ListingView(product, availability.getValue(product.id), family = null)
            }
            else {
                val listing = listingOf(family, members, attributes)
                ListingView(
                    product = listing.products.firstOrNull { filter.matches(it.attributes) } ?: product,
                    available = listing.products.sumOf { availability.getValue(it.id) },
                    family = listing
                )
            }
        }
        // A product that joined a family a moment ago can still be found on its own as well
        return Page(listings.distinctBy { it.family?.family?.id ?: it.product.id }, found.next)
    }

    /** [family] with those of [members] that are in it, whose attributes are among [attributes], since none is ever deleted */
    private fun listingOf(
        family: ProductFamily,
        members: Map<ProductId, Product>,
        attributes: Map<AttributeId, Attribute>
    ): FamilyListing {
        val products = family.products.mapNotNull { members[it.productId] }.filter { family.has(it) }
        return FamilyListing(
            family,
            products,
            options = family.attributes.map { id ->
                FamilyOption(
                    attribute = attributes.getValue(id),
                    values = products.mapNotNull { family.valuesOf(it.id)?.byAttribute?.get(id) }.distinct()
                )
            }
        )
    }

    /**
     * Finds the attributes a shopper can narrow the list by, with how many listings have each value,
     * as [ProductSearch.countValues] counts them, so a shopper can see what picking one would give.
     * Every value [filter] picks is listed, with 0 if no listing has it, so it can be unpicked.
     *
     * @param query what the shopper typed
     * @param filter the attribute values the shopper picked
     * @return a [FacetView] for each attribute the matching products have, leaving out any that
     * doesn't exist, which only a made-up filter could name
     */
    suspend fun findFacets(query: ProductQuery, filter: ProductFilter): List<FacetView> {
        val counts = productSearch.countValues(query, filter, limit = VALUES_PER_FACET)
        val attributes = attributeRepository.findByIds(counts.keys + filter.byAttribute.keys)
        return attributes.values.map { attribute ->
            val picked = filter.byAttribute[attribute.id].orEmpty()
            val counted = counts[attribute.id].orEmpty()
            val unseen = picked - counted.map { it.value }.toSet()
            FacetView(
                attribute,
                values = counted.map { FacetValueView(it.value, it.count, picked = it.value in picked) } +
                    unseen.map { value -> FacetValueView(value, count = 0, picked = true) }
            )
        }
    }

    /**
     * Finds one product as its own page shows it.
     *
     * @param id the product's ID
     * @return the product with how many are available, its attributes and its family, or
     * [CartServiceError.ProductNotFound]
     */
    suspend fun findProduct(id: ProductId): Result<ProductDetailsView, CartServiceError> =
        productRepository.findById(id)
            .toResultOr { ProductNotFound(id) }
            .map { product ->
                ProductDetailsView(
                    product,
                    available = findAvailability(setOf(id)).getValue(id),
                    attributes = attributeRepository.findByIds(product.attributes.ids),
                    family = findFamilyOf(product)
                )
            }
            .publishError()

    /** The family that [product] is in, or null if it's in none */
    private suspend fun findFamilyOf(product: Product): FamilyDetailsView? {
        val family = product.familyId?.let { productFamilyRepository.findById(it) }?.takeIf { it.has(product) } ?: return null
        val members = productRepository.findByIds(family.products.map { it.productId }.toSet())
        val listing = listingOf(family, members, attributeRepository.findByIds(family.attributes.toSet()))
        return FamilyDetailsView(listing, findAvailability(listing.products.map { it.id }.toSet()))
    }

    /**
     * Gives a shopper a cart, if they don't have one. Making one is a process of two saves, the
     * cart and then the shopper, so a shopper who makes two at once ends up with one of them, and
     * the other is left for the expiry to reap.
     *
     * @param shopperId the shopper
     * @return the shopper's cart, which is the one they had if it's still there, or a
     * [CartServiceError] saying why it couldn't be made
     */
    suspend fun createCart(shopperId: ShopperId): Result<CartView, CartServiceError> =
        (findCartOf(shopperId)?.let { Ok(it) } ?: startCart(shopperId))
            .andThen { cart -> viewOf(cart) }
            .publishError()

    /** A new cart for [shopperId], saved and then made theirs */
    private suspend fun startCart(shopperId: ShopperId): Result<Cart, CartServiceError> {
        val at = clock()
        val created = Cart.create(CartId.random(), shopperId, at)
        return cartRepository.save(created)
            .mapError(::CartRefused)
            .andThen { giveCart(shopperId, created.id, at) }
            .map { Cart.applyCreate(created) }
    }

    /** Makes [cartId] the shopper's cart, making the shopper if this is their first */
    private suspend fun giveCart(shopperId: ShopperId, cartId: CartId, at: Instant): Result<Unit, CartServiceError> =
        (shopperRepository.findShopper(shopperId)?.changeCart(cartId, at) ?: Ok(Shopper.create(shopperId, cartId, at)))
            .andThen { event -> shopperRepository.save(event) }
            .mapError(::ShopperRefused)

    /**
     * Finds a shopper's cart, with its products as they are now and what's changed about each since
     * it was added.
     *
     * @param shopperId the shopper
     * @return the cart, or a [CartServiceError] saying why it can't be shown, such as
     * [CartServiceError.NoCart] for a shopper who has none, or whose cart expired
     */
    suspend fun findCart(shopperId: ShopperId): Result<CartView, CartServiceError> =
        findCartOf(shopperId)
            .toResultOr { NoCart(shopperId) }
            .andThen { cart -> viewOf(cart) }
            .publishError()

    /** The shopper's cart, or null if they have none, or it expired */
    private suspend fun findCartOf(shopperId: ShopperId): Cart? =
        shopperRepository.findShopper(shopperId)?.let { shopper -> cartRepository.findCart(shopper.cartId) }

    /**
     * Puts some of a product in a cart, or adds to the item if it's already there, if there's
     * enough stock. The product's current version is recorded, so the cart can show what changes
     * later. An unknown product is reported after the cart is found but before the cart's own
     * checks, since the cart needs its version to handle the command.
     *
     * @param shopperId the shopper whose cart it is
     * @param productId the product
     * @param quantity how many to add
     * @return the cart after the change, or a [CartServiceError] saying why it can't
     */
    suspend fun addItem(
        shopperId: ShopperId,
        productId: ProductId,
        quantity: Int
    ): Result<CartView, CartServiceError> =
        changeCart(shopperId) { cart ->
            productRepository.findById(productId)
                .toResultOr { ProductNotFound(productId) }
                .andThen { product ->
                    cart.addItem(
                        productId,
                        productVersion = product.version,
                        quantity,
                        updatedAt = clock()
                    ).mapError(::CartRefused)
                }
        }

    /**
     * Sets how many of a product a cart holds, if there's enough stock for an increase.
     *
     * @param shopperId the shopper whose cart it is
     * @param productId the item's product
     * @param quantity how many it should hold
     * @return the cart after the change, or a [CartServiceError] saying why it can't
     */
    suspend fun changeItemQuantity(
        shopperId: ShopperId,
        productId: ProductId,
        quantity: Int
    ): Result<CartView, CartServiceError> =
        changeCart(shopperId) { cart -> cart.updateQuantity(productId, quantity, clock()).mapError(::CartRefused) }

    /**
     * Takes a product out of a cart.
     *
     * @param shopperId the shopper whose cart it is
     * @param productId the item's product
     * @return the cart after the change, or a [CartServiceError] saying why it can't
     */
    suspend fun removeItem(
        shopperId: ShopperId,
        productId: ProductId
    ): Result<CartView, CartServiceError> =
        changeCart(shopperId) { cart -> cart.removeItem(productId, clock()).mapError(::CartRefused) }

    /**
     * Records that the shopper has seen what changed in an item's product, so the cart stops
     * showing those changes.
     *
     * @param shopperId the shopper whose cart it is
     * @param productId the item's product
     * @param productVersion the version the shopper was shown, rather than the latest, so a change
     * made since then is still shown
     * @return the cart after the change, or a [CartServiceError] saying why it can't
     */
    suspend fun acknowledgeChanges(
        shopperId: ShopperId,
        productId: ProductId,
        productVersion: Int
    ): Result<CartView, CartServiceError> =
        changeCart(shopperId) { cart ->
            checkVersionExists(productId, productVersion)
                .andThen { cart.changeProductVersion(productId, productVersion, clock()).mapError(::CartRefused) }
        }

    /**
     * Removes the carts that no one has changed for [Cart.EXPIRES_AFTER], so that carts that
     * shoppers have left don't pile up. It's one run, which a periodic job repeats. A failure is
     * reported rather than thrown, and the next run tries again.
     *
     * @return what happened, which is also reported: [CartsExpired] if any expired,
     * [CartServiceError.CartExpiryFailed] if the run failed, or nothing if none was due
     */
    suspend fun expireCarts(): List<ServiceEvent> {
        val at = clock()
        return try {
            val expired = expireDue(at)
            if (expired > 0) {
                val event = CartsExpired(at, expired)
                serviceLog.recordEvent(event)
                listOf(event)
            }
            else {
                emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = CartExpiryFailed(at, e)
            serviceLog.recordError(failed)
            listOf(failed)
        }
    }

    /**
     * How many due carts were recorded as expired, read a batch at a time so that a backlog never
     * has to be held at once. A cart that a checkout holds is passed over, and so is one that a
     * shopper changed since it was read, since its save then conflicts.
     */
    private suspend fun expireDue(at: Instant): Int {
        var expired = 0
        var after: CartCursor? = null
        do {
            val due = cartRepository.findDue(at, after, Page.SIZE)
            expired += due.items.count { cart ->
                cart.expire(at).andThen { event -> cartRepository.save(event) }.isOk
            }
            after = due.next
        } while (after != null)
        return expired
    }

    /** The view is built after the change is saved, so failing to build it doesn't undo the change */
    private suspend fun changeCart(
        shopperId: ShopperId,
        change: suspend (cart: Cart) -> Result<CartEvent, CartServiceError>
    ): Result<CartView, CartServiceError> =
        tryToChangeCart(shopperId, change).andThen { cart -> viewOf(cart) }.publishError()

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, CartServiceError>.publishError(): Result<T, CartServiceError> =
        onErr { error -> serviceLog.recordError(error) }

    /** The cart itself refuses a change while a checkout holds it, and its version makes that atomic */
    private suspend fun tryToChangeCart(
        shopperId: ShopperId,
        change: suspend (cart: Cart) -> Result<CartEvent, CartServiceError>
    ): Result<Cart, CartServiceError> =
        findCartOf(shopperId)
            .toResultOr { NoCart(shopperId) }
            .andThen { found ->
                releaseEndedCheckout(
                    cart = found,
                    cartRepository,
                    checkoutRepository,
                    inventory,
                    at = clock()
                ).mapError(::CartRefused)
            }
            .andThen { cart ->
                change(cart)
                    .andThen { event -> checkStock(cart, event).map { event } }
                    .andThen { event ->
                        cartRepository.save(event)
                            .map { cart.applyEvent(event) }
                            .mapError(::CartRefused)
                    }
            }

    /** Whether the product has reached [productVersion], which it can't have if there's no such product */
    private suspend fun checkVersionExists(
        productId: ProductId,
        productVersion: Int
    ): Result<Unit, CartServiceError> =
        productRepository.findById(productId)
            .toResultOr { ProductNotFound(productId) }
            .andThen { product ->
                if (productVersion > product.version) {
                    Err(ProductVersionNotFound(productId, productVersion))
                } else {
                    Ok(Unit)
                }
            }

    /** How many of each product can be added to a cart now */
    private suspend fun findAvailability(ids: Set<ProductId>): Map<ProductId, Int> =
        inventory.findAvailability(ids, clock())

    /** The cart with each product and what's changed about it, or every product that's missing */
    private suspend fun viewOf(cart: Cart): Result<CartView, CartServiceError> =
        productRepository.findEvery(cart.productIds)
            .mapError { missing -> ProductsNotFound(cart.id, missing) }
            .map { products ->
                val checkoutPrices = findCheckoutPrices(cart)
                val items = cart.items.map { item ->
                    val product = products.getValue(item.productId)
                    val price = checkoutPrices[item.productId] ?: product.price
                    CartItemView(
                        item,
                        product,
                        lineTotal = product.price * item.quantity,
                        changes = product.changesSince(findAsAdded(item), price)
                    )
                }
                CartView(cart, items, items.map { it.lineTotal }.fold(Money.zero(Money.USD), Money::plus))
            }

    /**
     * The prices fixed by the checkout holding the cart, if one is still active. These are what the
     * shopper pays, so a later price change isn't one they need to see.
     */
    private suspend fun findCheckoutPrices(cart: Cart): Map<ProductId, Money> =
        checkoutRepository.findOpen(cart.id)
            ?.takeUnless { it.isExpiredAt(clock()) }
            ?.lines
            ?.associate { line -> line.productId to line.unitPrice }
            .orEmpty()

    /** The product as it was when [item] was added */
    private suspend fun findAsAdded(item: CartItem): Product =
        productRepository.findVersion(item.productId, item.productVersion)
            ?: throw IllegalStateException(
                "Product ${item.productId} has no version ${item.productVersion}, " +
                "although products and their history are never deleted"
            )

    /**
     * Checks that stock covers any increase in quantity. This is advisory because nothing is held:
     * two carts can both pass, and checkout makes the final decision.
     */
    private suspend fun checkStock(cart: Cart, event: CartEvent): Result<Unit, CartServiceError> =
        increaseIn(cart, event)
            ?.let { (productId, quantity) -> checkAvailable(productId, quantity) }
            ?: Ok(Unit)

    /**
     * The product that [event] raises the quantity of, and that quantity, or null if it raises none.
     * A decrease is always allowed, even if the cart holds more than is now available.
     */
    private fun increaseIn(cart: Cart, event: CartEvent): Pair<ProductId, Int>? =
        when (event) {
            is CartItemAdded -> event.productId to event.quantity
            is CartItemQuantityUpdated -> event.productId to event.quantity
            is CartCreated, is CartItemProductVersionChanged, is CartItemRemoved, is CartCheckoutStarted,
            is CartCheckoutEnded, is CartCheckedOut, is CartExpired -> null
        }
            ?.takeIf { (productId, quantity) -> quantity > (cart.findItemByProductId(productId)?.quantity ?: 0) }

    /** Whether [quantity] of the product is available, which it can't be if there's no such product */
    private suspend fun checkAvailable(productId: ProductId, quantity: Int): Result<Unit, CartServiceError> =
        productRepository.findById(productId)
            .toResultOr { ProductNotFound(productId) }
            .andThen { product ->
                val available = findAvailability(setOf(productId)).getValue(productId)
                if (quantity > available) {
                    Err(
                        InsufficientStock(
                            ProductShortage(
                                productId,
                                translations = product.translations,
                                requested = quantity,
                                available
                            )
                        )
                    )
                }
                else {
                    Ok(Unit)
                }
            }
}
