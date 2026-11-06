package io.dfox.commerce.api

import io.dfox.commerce.domain.CartCheckedOut
import io.dfox.commerce.domain.CartCreated
import io.dfox.commerce.domain.CartItemAdded
import io.dfox.commerce.domain.CartItemQuantityUpdated
import io.dfox.commerce.domain.CartEvent
import io.dfox.commerce.domain.CartItemRemoved
import kotlin.time.Instant
import kotlin.uuid.Uuid

data class Event(
    val type: String,
    val cartId: Uuid,
    val sequenceNumber: Int,
    val createdAt: Instant,
    val productId: Uuid? = null,
    val quantity: Int? = null
)

fun CartEvent.toApi(): Event =
    when (this) {
        is CartCreated ->
            Event("CartCreated", id, sequenceNumber, createdAt)
        is CartItemAdded ->
            Event("CartItemAdded", id, sequenceNumber, createdAt, productId, quantity)
        is CartItemQuantityUpdated ->
            Event("CartItemQuantityUpdated", id, sequenceNumber, createdAt, productId, quantity)
        is CartItemRemoved ->
            Event("CartItemRemoved", id, sequenceNumber, createdAt, productId)
        is CartCheckedOut ->
            Event("CartCheckedOut", id, sequenceNumber, createdAt)
    }
