package io.dfox.commerce.service.sales.cart

import com.github.michaelbull.result.*
import io.dfox.commerce.service.sales.cart.CartServiceError.CartExpiryFailed
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.sales.cart.CartServiceError.NoCart
import io.dfox.commerce.service.sales.cart.CartServiceError.ShopperRefused
import io.dfox.commerce.service.sales.cart.CartServiceError.ShopperLeaveFailed
import io.dfox.commerce.service.sales.cart.CartServiceError.InsufficientStock
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductVersionNotFound
import io.dfox.commerce.service.sales.cart.CartServiceError.ProductsNotFound
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.shopper.NotTheirCart
import io.dfox.commerce.domain.sales.shopper.SameCart
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperCursor
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperNotFound
import io.dfox.commerce.domain.sales.shopper.ShopperRemoved
import io.dfox.commerce.domain.sales.shopper.ShopperRepository
import io.dfox.commerce.domain.sales.shopper.ShopperSignedIn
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
     * shopper and then the cart, so a shopper who has left is refused before any cart is saved. A
     * shopper who makes two at once ends up with one of them, since the other's save to the shopper
     * conflicts.
     *
     * @param shopperId the shopper
     * @param signedIn whether they signed in, which a new shopper records, so they're kept when
     * their cart expires
     * @return the shopper's cart, which is the one they had if it's still there, or a
     * [CartServiceError] saying why it couldn't be made, such as [ShopperRemoved] inside
     * [CartServiceError.ShopperRefused] for an anonymous shopper who has left, which isn't reported,
     * since the caller starts them afresh
     */
    suspend fun createCart(shopperId: ShopperId, signedIn: Boolean): Result<CartView, CartServiceError> =
        (findCartOf(shopperId)?.let { Ok(it) } ?: startCart(shopperId, signedIn))
            .andThen { cart -> viewOf(cart) }
            .onErr { error ->
                if (error != ShopperRefused(ShopperRemoved(shopperId))) {
                    serviceLog.recordError(error)
                }
            }

    /**
     * A new cart for [shopperId], made theirs and then saved. A cart that then can't be saved leaves
     * the shopper naming a cart that doesn't exist, which is the same to them as one that expired.
     */
    private suspend fun startCart(shopperId: ShopperId, signedIn: Boolean): Result<Cart, CartServiceError> {
        val at = clock()
        val created = Cart.create(CartId.random(), shopperId, at)
        return giveCart(shopperId, cartId = created.id, signedIn, at)
            .andThen { cartRepository.save(created).mapError(::CartRefused) }
            .map { Cart.applyCreate(created) }
    }

    /**
     * Makes [cartId] the shopper's cart, making the shopper if this is their first. A shopper who
     * was found but isn't there to save to has left since, so they're refused as one who had left.
     */
    private suspend fun giveCart(shopperId: ShopperId, cartId: CartId, signedIn: Boolean, at: Instant): Result<Unit, CartServiceError> =
        (shopperRepository.findShopper(shopperId)?.changeCart(cartId, at) ?: Ok(Shopper.create(id = shopperId, cartId, createdAt = at, signedIn)))
            .andThen { event -> shopperRepository.save(event) }
            .mapError { error -> if (error is ShopperNotFound) ShopperRemoved(shopperId) else error }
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

    /**
     * The shopper's cart, or null if they have none, or it expired, with any carts that were waiting
     * to be merged into it merged first, where they can be.
     */
    private suspend fun findCartOf(shopperId: ShopperId): Cart? {
        val shopper = shopperRepository.findShopper(shopperId) ?: return null
        var settled = shopper
        for (waiting in shopper.waiting) {
            settled = mergeWaiting(settled, waiting)
        }
        return findOwned(settled.cartId, shopperId)
    }

    /** The cart, if it's [owner]'s, which it isn't once it has moved to the account they signed in to */
    private suspend fun findOwned(cartId: CartId, owner: ShopperId): Cart? =
        cartRepository.findCart(cartId)?.takeIf { it.owner == owner }

    /**
     * Moves an anonymous shopper's cart to the account they signed in to. The cart's owner changes
     * first, which also moves a checkout holding it, so a shopper who signs in while paying can
     * still finish. Then the account's shopper is given it: as their cart, if they have none, or
     * else waiting to be merged into theirs, which happens when they next use their cart, once no
     * checkout holds either. If a checkout holds only the one that moved, it's their cart, and the
     * account's waits, so the shopper still sees their checkout. Each step can be tried again if
     * it stops part way, so signing in again finishes the move. Last, the anonymous shopper leaves,
     * since nothing will find them again.
     *
     * @param from the anonymous shopper
     * @param to the account's shopper
     * @return nothing, which includes when [from] has no cart to move, or a [CartServiceError]
     * saying why it couldn't be moved, such as another request changing the cart first
     */
    suspend fun moveCart(from: ShopperId, to: ShopperId): Result<Unit, CartServiceError> {
        val at = clock()
        val cart = findCartOf(from) ?: shopperRepository.findShopper(from)?.let { findOwned(it.cartId, to) } ?: return Ok(Unit)
        return releaseEndedCheckout(cart, cartRepository, checkoutRepository, inventory, at)
            .mapError(::CartRefused)
            .andThen { released -> changeOwner(released, to, at).map { released.checkoutId != null } }
            .andThen { held -> receiveCart(shopperId = to, cartId = cart.id, held, at) }
            .onOk { val _ = leave(from, cart.id, at) }
            .publishError()
    }

    /** Moves [cart] to [owner], which it may have moved to already, in a move that stopped part way */
    private suspend fun changeOwner(cart: Cart, owner: ShopperId, at: Instant): Result<Unit, CartServiceError> =
        cart.changeOwner(owner, at)
            .andThen { event -> cartRepository.save(event) }
            .recoverIf({ it is CartAlreadyOwned }) { }
            .mapError(::CartRefused)

    /** Gives [shopperId] the cart that moved to them, as their cart if [held] and theirs isn't, or else waiting */
    private suspend fun receiveCart(shopperId: ShopperId, cartId: CartId, held: Boolean, at: Instant): Result<Unit, CartServiceError> {
        val shopper = shopperRepository.findShopper(shopperId)
        val theirs = shopper?.let { findOwned(it.cartId, shopperId) }
        val event = when {
            shopper == null -> Ok(Shopper.create(id = shopperId, cartId, createdAt = at, signedIn = true))
            theirs == null -> shopper.changeCart(cartId, at)
            else -> shopper.receiveCart(cartId, open = held && theirs.checkoutId == null, at)
        }
        return event
            .andThen { shopperRepository.save(it) }
            .recoverIf({ it is SameCart }) { }
            .mapError(::ShopperRefused)
    }

    /**
     * Removes [shopperId] once [cartId] has gone, if they're an anonymous shopper whose cart it was,
     * and says whether they left. A shopper who signed in, or has another cart now, stays. Anything
     * else is reported and left, since the cart has gone either way, and the sweep tries again.
     */
    private suspend fun leave(shopperId: ShopperId, cartId: CartId, at: Instant): Boolean =
        try {
            val shopper = shopperRepository.findShopper(shopperId)
            shopper != null && shopper.leave(cartId, at)
                .andThen { event -> shopperRepository.save(event) }
                .onErr { error ->
                    if (error !is ShopperSignedIn && error !is NotTheirCart) {
                        serviceLog.recordError(ShopperRefused(error))
                    }
                }
                .isOk
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Thrown from inside the sweep's count, it would stop the sweep and lose the count
            serviceLog.recordError(ShopperLeaveFailed(at, shopperId, cause = e))
            false
        }

    /**
     * Merges a cart that was waiting into the shopper's, unless a checkout still holds either, and
     * returns the shopper as they are after it. It's three saves: the items into their cart, which
     * remembers the cart they came from, so they can't be added twice; the waiting cart, which is
     * removed; and the shopper, who stops waiting. One that fails is reported and left for the
     * shopper's next request to try again, so a merge never stops the shopper using their cart.
     */
    private suspend fun mergeWaiting(shopper: Shopper, cartId: CartId): Shopper {
        val at = clock()
        val waiting = findOwned(cartId, shopper.id)
        val theirs = findOwned(shopper.cartId, shopper.id)
        val merged = when {
            // Merged or expired already, or it's become their cart
            waiting == null || cartId == shopper.cartId -> Ok(true)
            // Theirs expired, so the waiting one is theirs instead
            theirs == null -> shopper.changeCart(cartId, at)
                .andThen { event -> shopperRepository.save(event) }
                .map { true }
                .mapError(::ShopperRefused)
            else -> mergeInto(theirs, waiting, at)
        }
        return merged
            .andThen { done -> if (done) findShopperAfter(shopper).andThen { current -> stopWaiting(current, cartId, at) } else Ok(shopper) }
            .getOrElse { error ->
                serviceLog.recordError(error)
                shopper
            }
    }

    /**
     * Merges [waiting]'s items into [theirs] and removes it, and says whether it did, which it
     * doesn't while a checkout holds either. A checkout that has ended lets go of its cart first.
     */
    private suspend fun mergeInto(theirs: Cart, waiting: Cart, at: Instant): Result<Boolean, CartServiceError> {
        val (open, other) = listOf(theirs, waiting).map { cart ->
            releaseEndedCheckout(cart, cartRepository, checkoutRepository, inventory, at).getOrElse { error ->
                // A request began paying for its checkout, which still holds it
                return if (error is CheckoutInProgress) Ok(false) else Err(CartRefused(error))
            }
        }
        if (open.checkoutId != null || other.checkoutId != null) {
            return Ok(false)
        }
        return open.merge(other, at)
            .andThen { event -> cartRepository.save(event) }
            .recoverIf({ it is CartAlreadyMerged }) { }
            .andThen { other.mergeInto(open.id, at) }
            .andThen { event -> cartRepository.save(event) }
            .map { true }
            .mapError(::CartRefused)
    }

    /** The shopper as they are now, after a save that changed them */
    private suspend fun findShopperAfter(shopper: Shopper): Result<Shopper, CartServiceError> =
        Ok(shopperRepository.findShopper(shopper.id) ?: throw IllegalStateException("Shopper ${shopper.id} has gone"))

    /** Records that [cartId] no longer waits to be merged */
    private suspend fun stopWaiting(shopper: Shopper, cartId: CartId, at: Instant): Result<Shopper, CartServiceError> =
        shopper.cartMerged(cartId, at)
            .andThen { event -> shopperRepository.save(event).map { shopper.applyEvent(event) } }
            .mapError(::ShopperRefused)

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
     * shoppers have left don't pile up, and then the anonymous shoppers whose cart has gone without
     * them leaving. It's one run, which a periodic job repeats. A failure is reported rather than
     * thrown, and the next run tries again.
     *
     * @return what happened, which is also reported: [CartsExpired] if any carts expired,
     * [ShoppersLeft] if any shoppers whose cart had gone left, [CartServiceError.CartExpiryFailed]
     * if the run failed, or nothing if none was due
     */
    suspend fun expireCarts(): List<ServiceEvent> {
        val at = clock()
        return try {
            val expired = expireDue(at)
            val left = leaveGone(at)
            val events = listOfNotNull(
                CartsExpired(at, expired).takeIf { expired > 0 },
                ShoppersLeft(at, left).takeIf { left > 0 }
            )
            events.forEach { event -> serviceLog.recordEvent(event) }
            events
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
     * shopper changed since it was read, since its save then conflicts. An expired cart's anonymous
     * shopper leaves too, so shoppers don't pile up where carts don't.
     */
    private suspend fun expireDue(at: Instant): Int {
        var expired = 0
        var after: CartCursor? = null
        do {
            val due = cartRepository.findDue(at, after, Page.SIZE)
            expired += due.items.count { cart ->
                cart.expire(at)
                    .andThen { event -> cartRepository.save(event) }
                    .onOk { val _ = leave(cart.owner, cart.id, at) }
                    .isOk
            }
            after = due.next
        } while (after != null)
        return expired
    }

    /**
     * How many anonymous shoppers left whose cart had gone without them, read a batch at a time from
     * those due. These are the ones whose leaving failed, or whose node stopped before it, when their
     * cart expired or moved to the account they signed in to. One whose cart moved stays until it's
     * gone from there too, by expiring or being merged, since a sign-in that stopped part way finds
     * the cart through them when it's tried again.
     */
    private suspend fun leaveGone(at: Instant): Int {
        var left = 0
        var after: ShopperCursor? = null
        do {
            val due = shopperRepository.findDue(at, after, Page.SIZE)
            left += due.items.count { shopper ->
                cartRepository.findCart(shopper.cartId) == null && leave(shopper.id, shopper.cartId, at)
            }
            after = due.next
        } while (after != null)
        return left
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
            is CartCheckoutEnded, is CartCheckedOut, is CartExpired, is CartOwnerChanged, is CartItemsMerged, is CartMerged -> null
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
