package io.dfox.commerce.api

import kotlin.time.Instant
import kotlin.uuid.Uuid

data class CartItem (
    val productId: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money,
    val updatedAt: Instant
)
