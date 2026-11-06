package io.dfox.commerce.domain

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import kotlin.time.Instant
import kotlin.uuid.Uuid

class Cart private constructor(
    val id: Uuid,
    val version: Int,
    val items: List<CartItem>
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
                is CartCreated, is CartItemRemoved, is CartCheckedOut -> Unit
            }
        }

        fun create(id: Uuid, createdAt: Instant) =
            CartCreated(id, createdAt)

        fun applyCreate(event: CartCreated) =
            Cart(event.id, 0, emptyList())

        fun applyCreate(id: Uuid, createdAt: Instant): Cart =
            applyCreate(create(id, createdAt))
    }

    fun applyEvent(mutation: (cart: Cart) -> CartEvent): Cart {
        return applyEvent(mutation(this))
    }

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
            is CartCheckedOut -> Cart(id, version + 1, emptyList())
            is CartCreated ->
                throw IllegalStateException("Cannot apply CartCreated to existing cart")
        }
    }

    private fun checkEventItemExists(productId: Uuid) {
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
                event.quantity,
                event.createdAt
            )
        )
    }

    private fun applyCartItemRemoved(event: CartItemRemoved): Cart {
        checkEventItemExists(event.productId)
        return Cart(
            id,
            version + 1,
            items.filterNot { item ->
                item.productId == event.productId
            }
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
                        event.quantity,
                        event.createdAt
                    )
                } else {
                    item
                }
            }
        )
    }

    class CartItem private constructor(
        val productId: Uuid,
        val quantity: Int,
        val updatedAt: Instant
    ) {
        init {
            if (!isValidQuantity(quantity)) {
                throw IllegalArgumentException("Invalid quantity: $quantity")
            }
        }

        companion object {
            // Factory method accessible only where allowed
            internal fun create(
                productId: Uuid,
                quantity: Int,
                updatedAt: Instant
            ): CartItem {
                return CartItem(productId, quantity, updatedAt)
            }
        }
    }

    fun findItemByProductId(productId: Uuid): CartItem? =
        items.find { item -> item.productId == productId }

    fun size(): Int = items.size

    fun addItem(
        productId: Uuid,
        quantity: Int,
        updatedAt: Instant
    ): Result<CartEvent, CartError> {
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
        productId: Uuid,
        quantity: Int,
        updatedAt: Instant
    ): Result<CartEvent, CartError> =
        if (findItemByProductId(productId) == null) {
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
        productId: Uuid,
        updatedAt: Instant
    ): Result<CartEvent, CartError> =
        if (findItemByProductId(productId) == null) {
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
}