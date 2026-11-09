package io.dfox.commerce.domain.cart

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.inventory.ReservationId
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.EntityWithEvent
import kotlin.time.Instant

/** [checkoutId] is the reservation of the checkout holding the cart, if one is, which stops its items changing. */
class Cart private constructor(
    val id: CartId,
    val version: Int,
    val items: List<CartItem>,
    val checkoutId: ReservationId? = null
) {
    companion object {
        const val MAX_QUANTITY = Int.MAX_VALUE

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
                is CartCreated, is CartItemRemoved, is CartCheckoutStarted, is CartCheckoutEnded,
                is CartCheckedOut -> Unit
            }
        }

        fun create(id: CartId, createdAt: Instant) =
            CartCreated(id, createdAt)

        fun applyCreate(event: CartCreated) =
            Cart(event.id, 0, emptyList())

        fun applyCreate(id: CartId, createdAt: Instant): Cart =
            applyCreate(create(id, createdAt))
    }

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
            is CartCheckoutStarted -> {
                if (checkoutId != null) {
                    throw IllegalStateException("Cart is already checking out: $id")
                }
                Cart(id, version + 1, items, event.reservationId)
            }
            is CartCheckoutEnded -> {
                checkEventCheckout(event.reservationId)
                Cart(id, version + 1, items)
            }
            is CartCheckedOut -> {
                checkEventCheckout(event.reservationId)
                Cart(id, version + 1, emptyList())
            }
            is CartCreated ->
                throw IllegalStateException("Cannot apply CartCreated to existing cart")
        }
    }

    private fun checkEventCheckout(reservationId: ReservationId) {
        if (checkoutId != reservationId) {
            throw IllegalStateException("Cart isn't checking out under $reservationId: $id")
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
            version + 1,
            items + CartItem.create(
                event.productId,
                event.productVersion,
                event.quantity,
                event.createdAt
            ),
            checkoutId
        )
    }

    private fun applyCartItemRemoved(event: CartItemRemoved): Cart {
        checkEventItemExists(event.productId)
        return Cart(
            id,
            version + 1,
            items.filterNot { item ->
                item.productId == event.productId
            },
            checkoutId
        )
    }

    private fun applyCartItemQuantityUpdated(event: CartItemQuantityUpdated): Cart {
        checkEventQuantity(event.quantity)
        checkEventItemExists(event.productId)
        return Cart(
            id,
            version + 1,
            items.map { item ->
                if (item.productId == event.productId) {
                    CartItem.create(
                        item.productId,
                        item.productVersion,
                        event.quantity,
                        event.createdAt
                    )
                } else {
                    item
                }
            },
            checkoutId
        )
    }

    /** [productVersion] is the product's version when it was added, which a change of quantity keeps */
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
            ) = CartItem(productId, productVersion, quantity, updatedAt)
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
                    version + 1,
                    updatedAt,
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
                        version + 1,
                        updatedAt,
                        productId,
                        quantity + existingQuantity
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
                    version + 1,
                    updatedAt,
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
                    version + 1,
                    updatedAt,
                    productId
                )
        )
    }

    /** Holds the cart for the checkout under [reservationId], so that its items can't change */
    fun startCheckout(reservationId: ReservationId, at: Instant): Result<CartEvent, CartError> =
        if (checkoutId != null) {
            Err(CheckoutInProgress(checkoutId))
        }
        else {
            Ok(CartCheckoutStarted(id, version + 1, at, reservationId))
        }

    /** The cart as the checkout holding it sees it, if one is */
    val heldCheckout: HeldCart?
        get() = checkoutId?.let { Held(it) }

    /** The cart as the checkout under [reservationId] sees it, or null if that checkout doesn't hold it */
    fun heldBy(reservationId: ReservationId): HeldCart? =
        if (checkoutId == reservationId) Held(reservationId) else null

    /**
     * A cart that a checkout holds. Only that checkout can end the hold or buy the cart, and only
     * it can get one of these, so neither can fail.
     */
    sealed interface HeldCart {
        val reservationId: ReservationId

        /** Lets the cart change again after its checkout ended without a sale */
        fun endCheckout(at: Instant): CartEvent

        /** Empties the cart, because its checkout bought its items */
        fun checkOut(at: Instant): CartEvent
    }

    private inner class Held(override val reservationId: ReservationId) : HeldCart {
        override fun endCheckout(at: Instant): CartEvent = CartCheckoutEnded(id, version + 1, at, reservationId)

        override fun checkOut(at: Instant): CartEvent = CartCheckedOut(id, version + 1, at, reservationId)
    }
}
