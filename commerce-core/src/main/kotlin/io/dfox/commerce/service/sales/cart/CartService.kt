package io.dfox.commerce.service.sales.cart

import com.github.michaelbull.result.*
import io.dfox.commerce.service.sales.cart.CartServiceError.CartExpiryFailed
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.sales.cart.CartServiceError.InsufficientStock
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductVersionNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductsNotFound
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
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

class CartService(
    private val cartRepository: CartRepository,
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
     * A page of the listings that [query] and [filter] match, in order of their names in
     * [language], after [after] or from the first. A family is one listing, which shows its first
     * product that [filter] matches. The search can be a moment behind the catalog, but each
     * listing is as the catalog has it now.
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
     * Each attribute that the products [query] matches have, with how many listings have each value, as
     * [ProductSearch.countValues] counts them, so a shopper can see what picking one would give.
     * Every value [filter] picks is listed, with 0 if no listing has it, so it can be unpicked. An
     * attribute that doesn't exist, which only a made-up filter could name, is left out.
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

    /** One product as its own page shows it, with how many are available, its attributes and its family */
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
     * Makes an empty cart for a new shopper. Its ID is random, so only whoever is given it can
     * find the cart again.
     */
    suspend fun createCart(): Result<CartView, CartServiceError> {
        val created = Cart.create(CartId.random(), clock())
        return cartRepository.save(created)
            .mapError(::CartRefused)
            .andThen { viewOf(Cart.applyCreate(created)) }
            .publishError()
    }

    suspend fun findCart(cartId: CartId): Result<CartView, CartServiceError> =
        cartRepository.findCart(cartId)
            .toResultOr { CartRefused(CartNotFound(cartId)) }
            .andThen { cart -> viewOf(cart) }
            .publishError()

    /**
     * Records the product's current version on the cart, so it can show what changes later. An
     * unknown product is reported after the cart is found but before the cart's own checks, since
     * the cart needs its version to handle the command.
     */
    suspend fun addItem(
        cartId: CartId,
        productId: ProductId,
        quantity: Int
    ): Result<CartView, CartServiceError> =
        changeCart(cartId) { cart ->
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

    suspend fun changeItemQuantity(
        cartId: CartId,
        productId: ProductId,
        quantity: Int
    ): Result<CartView, CartServiceError> =
        changeCart(cartId) { cart -> cart.updateQuantity(productId, quantity, clock()).mapError(::CartRefused) }

    suspend fun removeItem(
        cartId: CartId,
        productId: ProductId
    ): Result<CartView, CartServiceError> =
        changeCart(cartId) { cart -> cart.removeItem(productId, clock()).mapError(::CartRefused) }

    /**
     * Records that the shopper has seen the product as of [productVersion], which is the version
     * they were shown rather than the latest, so a change made since then is still shown.
     */
    suspend fun acknowledgeChanges(
        cartId: CartId,
        productId: ProductId,
        productVersion: Int
    ): Result<CartView, CartServiceError> =
        changeCart(cartId) { cart ->
            checkVersionExists(productId, productVersion)
                .andThen { cart.changeProductVersion(productId, productVersion, clock()).mapError(::CartRefused) }
        }

    /**
     * Reaps the carts that no one has changed for [Cart.EXPIRES_AFTER], so that carts that
     * shoppers have left don't pile up. A failure is reported rather than thrown, and the next run
     * tries again. What happened is reported as well as returned.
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
        cartId: CartId,
        change: suspend (cart: Cart) -> Result<CartEvent, CartServiceError>
    ): Result<CartView, CartServiceError> =
        tryToChangeCart(cartId, change).andThen { cart -> viewOf(cart) }.publishError()

    private suspend fun <T> Result<T, CartServiceError>.publishError(): Result<T, CartServiceError> =
        onErr { error -> serviceLog.recordError(error) }

    /** The cart itself refuses a change while a checkout holds it, and its version makes that atomic */
    private suspend fun tryToChangeCart(
        cartId: CartId,
        change: suspend (cart: Cart) -> Result<CartEvent, CartServiceError>
    ): Result<Cart, CartServiceError> =
        cartRepository.findCart(cartId)
            .toResultOr { CartRefused(CartNotFound(cartId)) }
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
