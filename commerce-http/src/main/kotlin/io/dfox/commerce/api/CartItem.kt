package io.dfox.commerce.api

import kotlin.time.Instant
import kotlin.uuid.Uuid

/** [changes] are what's different about the product since it was added, which is empty if nothing is */
data class CartItem (
    val productId: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money,
    val updatedAt: Instant,
    val changes: List<ProductChange>
)
