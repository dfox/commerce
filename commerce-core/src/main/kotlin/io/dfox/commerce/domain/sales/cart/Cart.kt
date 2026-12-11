package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * A shopper's basket of products, before they check out.
 *
 * @property id the cart's ID
 * @property owner the shopper it belongs to
 * @property version the sequence number of its latest event
 * @property items what's in it, in the order it was added
 * @property updatedAt when its latest event happened, so how long it's been left for
 * @property checkoutId the checkout holding it, which stops its items changing, or null if none is
 * @property mergedFrom the carts whose items have been merged into it, so a merge that stopped part
 * way, and is tried again, doesn't add them twice
 */
class Cart private constructor(
    val id: CartId,
    val owner: ShopperId,
    val version: Int,
    val items: List<CartItem>,
    val updatedAt: Instant,
    val checkoutId: CheckoutId? = null,
    val mergedFrom: Set<CartId> = emptySet()
) {
    /** Makes carts, from their events or from what a store kept */
    companion object {
        /** The most of one product a cart can hold */
        const val MAX_QUANTITY = Int.MAX_VALUE

        /** How long a cart can go without a change before it's reaped */
        val EXPIRES_AFTER = 30.days

        private fun isValidQuantity(quantity: Int) = quantity in 1..MAX_QUANTITY

        private fun checkEventQuantity(quantity: Int) {
            if (!isValidQuantity(quantity)) {
                throw IllegalStateException("Invalid quantity: $quantity")
            }
        }

        /**
         * Makes a new, empty cart.
         *
         * @param id the cart's ID
         * @param owner the shopper it belongs to
         * @param createdAt when it was made
         * @return the event that makes it, for the repository to save
         */
        fun create(id: CartId, owner: ShopperId, createdAt: Instant): CartCreated =
            CartCreated(id, owner, createdAt)

        /**
         * Turns a cart's creation into the cart.
         *
         * @param event the cart's creation
         * @return the empty cart it makes
         */
        fun applyCreate(event: CartCreated): Cart =
            Cart(event.id, event.owner, version = 0, items = emptyList(), updatedAt = event.createdAt)

        /**
         * Makes a new, empty cart without its event, for when only the cart is needed.
         *
         * @param id the cart's ID
         * @param owner the shopper it belongs to
         * @param createdAt when it was made
         * @return the empty cart
         */
        fun applyCreate(id: CartId, owner: ShopperId, createdAt: Instant): Cart =
            applyCreate(create(id, owner, createdAt))

        /**
         * Rebuilds a cart from its events, which is how a past version is loaded.
         *
         * @param events the cart's events, from its creation, in order
         * @return the cart as [events] leave it, or null if there are none, or if they end with
         * [CartExpired] or [CartMerged], since a cart that ended is removed rather than changed
         * @throws IllegalStateException if the events don't start with [CartCreated] and follow on
         */
        fun replay(events: List<CartEvent>): Cart? {
            val first = events.firstOrNull() ?: return null
            if (events.last().let { it is CartExpired || it is CartMerged }) {
                return null
            }
            if (first !is CartCreated) {
                throw IllegalStateException("History doesn't start with CartCreated: ${first.id}")
            }
            return events.drop(1).fold(applyCreate(first), Cart::applyEvent)
        }

        /**
         * Rebuilds a cart that a store kept, from the properties of the one it saved. Only stores may
         * call this (enforced by SourceRulesTest), since everything else changes a cart through its
         * events.
         *
         * @param id the cart's ID
         * @param owner the shopper it belongs to
         * @param version the sequence number of its latest event
         * @param items what's in it
         * @param updatedAt when its latest event happened
         * @param checkoutId the checkout holding it, or null if none is
         * @param mergedFrom the carts whose items have been merged into it
         * @return the cart
         * @throws IllegalArgumentException if what was kept isn't a valid cart, which only corrupted
         * state could cause
         */
        fun restore(
            id: CartId,
            owner: ShopperId,
            version: Int,
            items: List<StoredItem>,
            updatedAt: Instant,
            checkoutId: CheckoutId?,
            mergedFrom: Set<CartId>
        ): Cart {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            if (items.distinctBy { it.productId }.size != items.size) {
                throw IllegalArgumentException("Cart repeats a product: $id")
            }
            return Cart(
                id,
                owner,
                version,
                items = items.map { item ->
                    CartItem.create(
                        productId = item.productId,
                        productVersion = item.productVersion,
                        quantity = item.quantity,
                        updatedAt = item.updatedAt
                    )
                },
                updatedAt,
                checkoutId,
                mergedFrom
            )
        }
    }

    /**
     * An item as a store kept it, which only [restore] turns back into a [CartItem].
     *
     * @property productId the item's product
     * @property productVersion the product's version the item records
     * @property quantity how many
     * @property updatedAt when the item last changed
     */
    data class StoredItem(
        val productId: ProductId,
        val productVersion: Int,
        val quantity: Int,
        val updatedAt: Instant
    )

    /**
     * Applies one of the cart's events, which is how it changes, both live and when its events are
     * replayed.
     *
     * @param event the event, which must be the cart's next
     * @return the cart after the event
     * @throws IllegalStateException if the event is another cart's, isn't the next, or could only
     * come from a bug, such as adding an item that's already in the cart
     */
    fun applyEvent(event: CartEvent): Cart {
        if (event.id != id) {
            throw IllegalStateException(
                "Event belongs to another cart: " +
                "Cart: $id, " +
                "Event cart: ${event.id}"
            )
        }
        if (event !is CartCreated && event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        return when (event) {
            is CartItemAdded -> applyCartItemAdded(event)
            is CartItemRemoved -> applyCartItemRemoved(event)
            is CartItemQuantityUpdated -> applyCartItemQuantityUpdated(event)
            is CartItemProductVersionChanged -> applyCartItemProductVersionChanged(event)
            is CartCheckoutStarted -> {
                if (checkoutId != null) {
                    throw IllegalStateException("Cart is already checking out: $id")
                }
                Cart(
                    id,
                    owner,
                    version = version + 1,
                    items,
                    updatedAt = event.createdAt,
                    checkoutId = event.checkoutId,
                    mergedFrom
                )
            }
            is CartCheckoutEnded -> {
                checkEventCheckout(event.checkoutId)
                Cart(id, owner, version + 1, items, updatedAt = event.createdAt, mergedFrom = mergedFrom)
            }
            is CartCheckedOut -> {
                checkEventCheckout(event.checkoutId)
                Cart(id, owner, version + 1, emptyList(), updatedAt = event.createdAt, mergedFrom = mergedFrom)
            }
            is CartOwnerChanged -> Cart(id, event.owner, version + 1, items, updatedAt = event.createdAt, checkoutId, mergedFrom)
            is CartItemsMerged -> applyCartItemsMerged(event)
            is CartCreated ->
                throw IllegalStateException("Cannot apply CartCreated to existing cart")
            // The repository removes an expired cart, so there's nothing left to apply it to
            is CartExpired ->
                throw IllegalStateException("An expired cart is removed rather than changed: $id")
            is CartMerged ->
                throw IllegalStateException("A merged cart is removed rather than changed: $id")
        }
    }

    private fun checkEventCheckout(checkoutId: CheckoutId) {
        if (this.checkoutId != checkoutId) {
            throw IllegalStateException("Cart isn't held by checkout $checkoutId: $id")
        }
    }

    private fun checkEventItemExists(productId: ProductId) {
        if (findItemByProductId(productId) == null) {
            throw IllegalStateException("Item not in cart: $productId")
        }
    }

    private fun applyCartItemAdded(event: CartItemAdded): Cart {
        checkEventQuantity(event.quantity)
        if (findItemByProductId(event.productId) != null) {
            throw IllegalStateException("Item already in cart: ${event.productId}")
        }
        return Cart(
            id,
            owner,
            version = version + 1,
            items = items + CartItem.create(
                productId = event.productId,
                productVersion = event.productVersion,
                quantity = event.quantity,
                updatedAt = event.createdAt
            ),
            updatedAt = event.createdAt,
            checkoutId,
            mergedFrom
        )
    }

    private fun applyCartItemsMerged(event: CartItemsMerged): Cart {
        if (event.from in mergedFrom) {
            throw IllegalStateException("Cart ${event.from} was merged into $id already")
        }
        val merged = event.items.associateBy { it.productId }
        val kept = items.map { item ->
            merged[item.productId]?.let { CartItem.create(item.productId, item.productVersion, it.quantity, updatedAt = event.createdAt) } ?: item
        }
        val added = event.items.filter { findItemByProductId(it.productId) == null }.map { item ->
            CartItem.create(item.productId, item.productVersion, item.quantity, updatedAt = event.createdAt)
        }
        return Cart(
            id,
            owner,
            version = version + 1,
            items = kept + added,
            updatedAt = event.createdAt,
            checkoutId,
            mergedFrom + event.from
        )
    }

    private fun applyCartItemRemoved(event: CartItemRemoved): Cart {
        checkEventItemExists(event.productId)
        return Cart(
            id,
            owner,
            version = version + 1,
            items = items.filterNot { item ->
                item.productId == event.productId
            },
            updatedAt = event.createdAt,
            checkoutId,
            mergedFrom
        )
    }

    private fun applyCartItemQuantityUpdated(event: CartItemQuantityUpdated): Cart {
        checkEventQuantity(event.quantity)
        checkEventItemExists(event.productId)
        return Cart(
            id,
            owner,
            version = version + 1,
            items = items.map { item ->
                if (item.productId == event.productId) {
                    CartItem.create(
                        productId = item.productId,
                        productVersion = item.productVersion,
                        quantity = event.quantity,
                        updatedAt = event.createdAt
                    )
                }
                else {
                    item
                }
            },
            updatedAt = event.createdAt,
            checkoutId,
            mergedFrom
        )
    }

    private fun applyCartItemProductVersionChanged(event: CartItemProductVersionChanged): Cart {
        val existing = findItemByProductId(event.productId)
            ?: throw IllegalStateException("Item not in cart: ${event.productId}")
        if (event.productVersion <= existing.productVersion) {
            throw IllegalStateException(
                "Product version isn't newer: " +
                "Item: ${existing.productVersion}, " +
                "Event: ${event.productVersion}"
            )
        }
        return Cart(
            id,
            owner,
            version = version + 1,
            items = items.map { item ->
                if (item.productId == event.productId) {
                    CartItem.create(
                        productId = item.productId,
                        productVersion = event.productVersion,
                        quantity = item.quantity,
                        updatedAt = event.createdAt
                    )
                }
                else {
                    item
                }
            },
            updatedAt = event.createdAt,
            checkoutId,
            mergedFrom
        )
    }

    /**
     * Some of one product in a cart.
     *
     * @property productId the product
     * @property productVersion the product's version when it was added, or the one it was last
     * changed to, so the cart can show what's changed since. A change of quantity keeps it.
     * @property quantity how many
     * @property updatedAt when the item last changed
     */
    class CartItem private constructor(
        val productId: ProductId,
        val productVersion: Int,
        val quantity: Int,
        val updatedAt: Instant
    ) {
        init {
            if (!isValidQuantity(quantity)) {
                throw IllegalArgumentException("Invalid quantity: $quantity")
            }
        }

        /** Makes items, which only a cart may do */
        companion object {
            /**
             * Makes an item.
             *
             * @param productId the product
             * @param productVersion the product's version the item records
             * @param quantity how many
             * @param updatedAt when the item last changed
             * @return the item
             * @throws IllegalArgumentException if [quantity] isn't valid
             */
            // Private would hide this from Cart, so SourceRulesTest stops anything else calling it
            internal fun create(
                productId: ProductId,
                productVersion: Int,
                quantity: Int,
                updatedAt: Instant
            ): CartItem = CartItem(
                productId,
                productVersion,
                quantity,
                updatedAt
            )
        }
    }

    /**
     * Finds the item that holds a product.
     *
     * @param productId the product
     * @return the item, or null if the cart doesn't have the product
     */
    fun findItemByProductId(productId: ProductId): CartItem? =
        items.find { item -> item.productId == productId }

    /**
     * Counts the cart's items.
     *
     * @return how many products it has, however many of each
     */
    fun size(): Int = items.size

    /** Each product in the cart, once */
    val productIds: Set<ProductId>
        get() = items.map { it.productId }.toSet()

    /**
     * Puts some of a product in the cart, or adds to the item if it's already there.
     *
     * @param productId the product
     * @param productVersion the product's current version, which is only recorded if it's new to
     * the cart
     * @param quantity how many to add
     * @param updatedAt when it was added
     * @return the [CartEvent] saying what changed, or a [CartError] saying why it can't
     */
    fun addItem(
        productId: ProductId,
        productVersion: Int,
        quantity: Int,
        updatedAt: Instant
    ): Result<CartEvent, CartError> {
        if (checkoutId != null) {
            return Err(CheckoutInProgress(checkoutId))
        }
        if (!isValidQuantity(quantity)) {
            return Err(InvalidQuantity(quantity))
        }
        val index = items.indexOfFirst { it.productId == productId }
        return if (index == -1) {
            Ok(
                CartItemAdded(
                    id,
                    sequenceNumber = version + 1,
                    createdAt = updatedAt,
                    productId,
                    productVersion,
                    quantity
                )
            )
        }
        else {
            val existingQuantity = items[index].quantity
            if (quantity > MAX_QUANTITY - existingQuantity) {
                Err(
                    QuantityLimitExceeded(
                        productId,
                        existingQuantity,
                        quantity
                    )
                )
            }
            else {
                Ok(
                    CartItemQuantityUpdated(
                        id,
                        sequenceNumber = version + 1,
                        createdAt = updatedAt,
                        productId,
                        quantity = quantity + existingQuantity
                    )
                )
            }
        }
    }

    /**
     * Sets how many of a product the cart holds.
     *
     * @param productId the item's product
     * @param quantity how many it should hold
     * @param updatedAt when it changed
     * @return the [CartEvent] saying what changed, or a [CartError] saying why it can't
     */
    fun updateQuantity(
        productId: ProductId,
        quantity: Int,
        updatedAt: Instant
    ): Result<CartEvent, CartError> =
        if (checkoutId != null) {
            Err(CheckoutInProgress(checkoutId))
        }
        else if (findItemByProductId(productId) == null) {
            Err(ItemNotInCart(productId))
        }
        else if (!isValidQuantity(quantity)) {
            Err(InvalidQuantity(quantity))
        }
        else {
            Ok(
                CartItemQuantityUpdated(
                    id,
                    sequenceNumber = version + 1,
                    createdAt = updatedAt,
                    productId,
                    quantity
                )
            )
        }

    /**
     * Takes a product out of the cart.
     *
     * @param productId the item's product
     * @param updatedAt when it was taken out
     * @return the [CartEvent] saying what changed, or a [CartError] saying why it can't
     */
    fun removeItem(
        productId: ProductId,
        updatedAt: Instant
    ): Result<CartEvent, CartError> =
        if (checkoutId != null) {
            Err(CheckoutInProgress(checkoutId))
        }
        else if (findItemByProductId(productId) == null) {
            Err(ItemNotInCart(productId))
        }
        else {
            Ok(
                CartItemRemoved(
                    id,
                    sequenceNumber = version + 1,
                    createdAt = updatedAt,
                    productId
                )
        )
    }

    /**
     * Moves an item on to a later version of its product, once the shopper has seen what changed,
     * so the cart shows only changes made after it. The caller checks that the product has that
     * version.
     *
     * @param productId the item's product
     * @param productVersion the version the shopper was shown
     * @param updatedAt when they saw it
     * @return the [CartEvent] saying what changed, or a [CartError] saying why it can't
     */
    fun changeProductVersion(
        productId: ProductId,
        productVersion: Int,
        updatedAt: Instant
    ): Result<CartEvent, CartError> {
        if (checkoutId != null) {
            return Err(CheckoutInProgress(checkoutId))
        }
        val item = findItemByProductId(productId) ?: return Err(ItemNotInCart(productId))
        return if (productVersion <= item.productVersion) {
            Err(ProductVersionNotNewer(productId, item.productVersion, productVersion))
        }
        else {
            Ok(
                CartItemProductVersionChanged(
                    id,
                    sequenceNumber = version + 1,
                    createdAt = updatedAt,
                    productId,
                    productVersion
                )
            )
        }
    }

    /** When the cart can be reaped, if nothing changes it before then */
    val expiresAt: Instant
        get() = updatedAt + EXPIRES_AFTER

    /**
     * Says whether the cart has gone unchanged for long enough to be removed.
     *
     * @param at the time to judge it by
     * @return true if [at] is on or after [expiresAt]
     */
    fun isExpiredAt(at: Instant): Boolean = at >= expiresAt

    /**
     * Ends a cart that no one has changed for [EXPIRES_AFTER]. A checkout holding the cart keeps it
     * until the checkout ends, since the shopper is still using it.
     *
     * @param at the time it expires
     * @return [CartExpired], or a [CartError] saying why it can't expire yet
     */
    fun expire(at: Instant): Result<CartEvent, CartError> =
        if (checkoutId != null) {
            Err(CheckoutInProgress(checkoutId))
        }
        else if (!isExpiredAt(at)) {
            Err(CartNotExpired(id, expiresAt))
        }
        else {
            Ok(CartExpired(id, sequenceNumber = version + 1, createdAt = at))
        }

    /**
     * Moves the cart to another shopper, such as the account an anonymous shopper signed in to. A
     * checkout holding it doesn't stop it moving, since its items don't change, and the checkout
     * moves with it, so a shopper who signs in while paying can still finish.
     *
     * @param owner the shopper it's to belong to
     * @param at when it moved
     * @return [CartOwnerChanged], or [CartAlreadyOwned] if it's already theirs
     */
    fun changeOwner(owner: ShopperId, at: Instant): Result<CartEvent, CartError> =
        if (owner == this.owner) {
            Err(CartAlreadyOwned(id, owner))
        }
        else {
            Ok(CartOwnerChanged(id, sequenceNumber = version + 1, createdAt = at, owner))
        }

    /**
     * Adds another of the shopper's carts' items to this one. A product both have gets both
     * quantities, up to [MAX_QUANTITY], and keeps the version this cart records, and one only the
     * other has is added with the other's version. Stock isn't checked, since a checkout checks it.
     *
     * @param other the cart to merge in, whose items it doesn't change, since [mergeInto] removes it
     * @param at when they were merged
     * @return [CartItemsMerged], or a [CartError] saying why it can't, such as [CheckoutInProgress]
     * if a checkout holds either cart, or [CartAlreadyMerged] if [other] was merged in already
     * @throws IllegalArgumentException if [other] is this cart or another shopper's, which only a bug
     * could ask for
     */
    fun merge(other: Cart, at: Instant): Result<CartEvent, CartError> {
        require(other.id != id) { "A cart can't be merged into itself: $id" }
        require(other.owner == owner) { "Cart ${other.id} belongs to ${other.owner}, not $owner" }
        val held = checkoutId ?: other.checkoutId
        return when {
            other.id in mergedFrom -> Err(CartAlreadyMerged(other.id))
            held != null -> Err(CheckoutInProgress(held))
            else -> Ok(
                CartItemsMerged(
                    id,
                    sequenceNumber = version + 1,
                    createdAt = at,
                    from = other.id,
                    items = other.items.map { theirs ->
                        val ours = findItemByProductId(theirs.productId)
                        MergedItem(
                            productId = theirs.productId,
                            productVersion = ours?.productVersion ?: theirs.productVersion,
                            quantity = ours?.let { if (theirs.quantity > MAX_QUANTITY - it.quantity) MAX_QUANTITY else it.quantity + theirs.quantity }
                                ?: theirs.quantity
                        )
                    }
                )
            )
        }
    }

    /**
     * Ends the cart once its items have been merged into another of its shopper's carts, which
     * removes it.
     *
     * @param into the cart its items went to
     * @param at when it was merged
     * @return [CartMerged], or [CheckoutInProgress] if a checkout holds it
     */
    fun mergeInto(into: CartId, at: Instant): Result<CartEvent, CartError> =
        if (checkoutId != null) {
            Err(CheckoutInProgress(checkoutId))
        }
        else {
            Ok(CartMerged(id, sequenceNumber = version + 1, createdAt = at, into))
        }

    /**
     * Holds the cart for a checkout, so that its items can't change.
     *
     * @param checkoutId the checkout
     * @param at when it started
     * @return [CartCheckoutStarted], or [CheckoutInProgress] if another checkout holds it
     */
    fun startCheckout(checkoutId: CheckoutId, at: Instant): Result<CartEvent, CartError> =
        if (this.checkoutId != null) {
            Err(CheckoutInProgress(this.checkoutId))
        }
        else {
            Ok(CartCheckoutStarted(
                id,
                sequenceNumber = version + 1,
                createdAt = at,
                checkoutId
            ))
        }

    /**
     * The cart as the checkout holding it sees it, as a [HeldCart], or null if no checkout holds it
     */
    val heldCheckout: HeldCart?
        get() = checkoutId?.let { Held(it) }

    /**
     * Gives a checkout the cart it holds, which is the only way to end the hold or buy the cart.
     *
     * @param checkoutId the checkout
     * @return the cart as [checkoutId] sees it, or null if that checkout doesn't hold it
     */
    fun heldBy(checkoutId: CheckoutId): HeldCart? =
        if (this.checkoutId == checkoutId) Held(checkoutId) else null

    /**
     * A cart that a checkout holds, as that checkout sees it. A cart is held from [startCheckout]
     * until its checkout ends, and meanwhile every command that would change its items is refused
     * with [CheckoutInProgress]. Only the holding
     * [Checkout][io.dfox.commerce.domain.sales.checkout.Checkout] can get one of these, from
     * [heldBy], so ending the hold with [endCheckout] or buying the cart with [checkOut] can't fail.
     * `docs/design/checkout.md` explains why a checkout holds its cart.
     */
    sealed interface HeldCart {
        /** The checkout holding the cart */
        val checkoutId: CheckoutId

        /**
         * Lets the cart change again after its checkout ended without a sale.
         *
         * @param at when the checkout ended
         * @return [CartCheckoutEnded]
         */
        fun endCheckout(at: Instant): CartEvent

        /**
         * Empties the cart, because its checkout bought its items.
         *
         * @param at when they were bought
         * @return [CartCheckedOut]
         */
        fun checkOut(at: Instant): CartEvent
    }

    private inner class Held(override val checkoutId: CheckoutId) : HeldCart {
        override fun endCheckout(at: Instant): CartEvent = CartCheckoutEnded(
            id,
            sequenceNumber = version + 1,
            createdAt = at,
            checkoutId
        )

        override fun checkOut(at: Instant): CartEvent = CartCheckedOut(
            id,
            sequenceNumber = version + 1,
            createdAt = at,
            checkoutId
        )
    }
}
