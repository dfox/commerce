package io.dfox.commerce.api

import kotlin.time.Instant
import kotlin.uuid.Uuid

data class CartItem (
    val productId: Uuid,
    val quantity: Int,
    val updatedAt: Instant
)