package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.EntityWithEvent
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * [updatedAt] is when the cart's latest event happened, so how long it's been left for. [checkoutId]
 * is the checkout holding the cart, if one is, which stops its items changing.
 */
class Cart private constructor(
    val id: CartId,
    val version: Int,
    val items: List<CartItem>,
    val updatedAt: Instant,
    val checkoutId: CheckoutId? = null
) {
    companion object {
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
         * Checks what can be checked without the cart. The rest relies on the event coming from a
         * cart at the previous version, which is what a matching sequence number shows.
         */
        fun checkEvent(event: CartEvent) {
            when (event) {
                is CartItemAdded -> checkEventQuantity(event.quantity)
                is CartItemQuantityUpdated -> checkEventQuantity(event.quantity)
                is CartCreated, is CartItemProductVersionChanged, is CartItemRemoved, is CartCheckoutStarted,
                is CartCheckoutEnded, is CartCheckedOut, is CartExpired -> Unit
            }
        }

        fun create(id: CartId, createdAt: Instant) =
            CartCreated(id, createdAt)

        fun applyCreate(event: CartCreated) =
            Cart(event.id, version = 0, items = emptyList(), updatedAt = event.createdAt)

        fun applyCreate(id: CartId, createdAt: Instant): Cart =
            applyCreate(create(id, createdAt))

        /**
         * The cart as [events] leave it, which is how a past version is loaded. Null if
         * there are no events, or if they end with [CartExpired], since an expired cart is removed
         * rather than changed, so nothing is left of it.
         *
         * @throws IllegalStateException if the events don't start with [CartCreated] and follow on
         */
        fun replay(events: List<CartEvent>): Cart? {
            val first = events.firstOrNull() ?: return null
            if (events.last() is CartExpired) {
                return null
            }
            if (first !is CartCreated) {
                throw IllegalStateException("History doesn't start with CartCreated: ${first.id}")
            }
            return events.drop(1).fold(applyCreate(first), Cart::applyEvent)
        }

        /**
         * A cart a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes a cart through its events.
         */
        fun restore(
            id: CartId,
            version: Int,
            items: List<StoredItem>,
            updatedAt: Instant,
            checkoutId: CheckoutId?
        ): Cart {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            if (items.distinctBy { it.productId }.size != items.size) {
                throw IllegalArgumentException("Cart repeats a product: $id")
            }
            return Cart(
                id,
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
                checkoutId
            )
        }
    }

    /** An item as a store kept it, which only [restore] turns back into a [CartItem] */
    data class StoredItem(
        val productId: ProductId,
        val productVersion: Int,
        val quantity: Int,
        val updatedAt: Instant
    )

    fun applyMutation(
        mutation: (cart: Cart) -> Result<CartEvent, CartError>
    ): Result<EntityWithEvent<Cart, CartEvent>, CartError> =
        mutation(this).map { EntityWithEvent(applyEvent(it), it) }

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
                    version = version + 1,
                    items,
                    updatedAt = event.createdAt,
                    checkoutId = event.checkoutId
                )
            }
            is CartCheckoutEnded -> {
                checkEventCheckout(event.checkoutId)
                Cart(id, version + 1, items, updatedAt = event.createdAt)
            }
            is CartCheckedOut -> {
                checkEventCheckout(event.checkoutId)
                Cart(id, version + 1, emptyList(), updatedAt = event.createdAt)
            }
            is CartCreated ->
                throw IllegalStateException("Cannot apply CartCreated to existing cart")
            // The repository removes an expired cart, so there's nothing left to apply it to
            is CartExpired ->
                throw IllegalStateException("An expired cart is removed rather than changed: $id")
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
            version = version + 1,
            items = items + CartItem.create(
                productId = event.productId,
                productVersion = event.productVersion,
                quantity = event.quantity,
                updatedAt = event.createdAt
            ),
            updatedAt = event.createdAt,
            checkoutId
        )
    }

    private fun applyCartItemRemoved(event: CartItemRemoved): Cart {
        checkEventItemExists(event.productId)
        return Cart(
            id,
            version = version + 1,
            items = items.filterNot { item ->
                item.productId == event.productId
            },
            updatedAt = event.createdAt,
            checkoutId
        )
    }

    private fun applyCartItemQuantityUpdated(event: CartItemQuantityUpdated): Cart {
        checkEventQuantity(event.quantity)
        checkEventItemExists(event.productId)
        return Cart(
            id,
            version = version + 1,
            items = items.map { item ->
                if (item.productId == event.productId) {
                    CartItem.create(
                        productId = item.productId,
                        productVersion = item.productVersion,
                        quantity = event.quantity,
                        updatedAt = event.createdAt
                    )
                } else {
                    item
                }
            },
            updatedAt = event.createdAt,
            checkoutId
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
            version = version + 1,
            items = items.map { item ->
                if (item.productId == event.productId) {
                    CartItem.create(
                        productId = item.productId,
                        productVersion = event.productVersion,
                        quantity = item.quantity,
                        updatedAt = event.createdAt
                    )
                } else {
                    item
                }
            },
            updatedAt = event.createdAt,
            checkoutId
        )
    }

    /**
     * [productVersion] is the product's version when it was added, or the one it was last changed
     * to. A change of quantity keeps it.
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

        companion object {
            // Private would hide this from Cart, so SourceRulesTest stops anything else calling it
            internal fun create(
                productId: ProductId,
                productVersion: Int,
                quantity: Int,
                updatedAt: Instant
            ) = CartItem(
                productId,
                productVersion,
                quantity,
                updatedAt
            )
        }
    }

    fun findItemByProductId(productId: ProductId): CartItem? =
        items.find { item -> item.productId == productId }

    fun size(): Int = items.size

    /** Each product in the cart, once */
    val productIds: Set<ProductId>
        get() = items.map { it.productId }.toSet()

    /** [productVersion] is the product's current version, which is only recorded if it's new to the cart */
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
     * Moves the item on to a later [productVersion] of its product, so the cart shows only changes
     * made after it. The caller checks that the product has that version.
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

    fun isExpiredAt(at: Instant): Boolean = at >= expiresAt

    /**
     * Ends a cart that no one has changed for [EXPIRES_AFTER]. A checkout holding the cart keeps it
     * until the checkout ends, since the shopper is still using it.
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

    /** Holds the cart for the checkout [checkoutId], so that its items can't change */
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

    /** The cart as the checkout holding it sees it, if one is */
    val heldCheckout: HeldCart?
        get() = checkoutId?.let { Held(it) }

    /** The cart as the checkout [checkoutId] sees it, or null if that checkout doesn't hold it */
    fun heldBy(checkoutId: CheckoutId): HeldCart? =
        if (this.checkoutId == checkoutId) Held(checkoutId) else null

    /**
     * A cart that a checkout holds. Only that checkout can end the hold or buy the cart, and only
     * it can get one of these, so neither can fail.
     */
    sealed interface HeldCart {
        val checkoutId: CheckoutId

        /** Lets the cart change again after its checkout ended without a sale */
        fun endCheckout(at: Instant): CartEvent

        /** Empties the cart, because its checkout bought its items */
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
