package io.dfox.commerce.api

import io.dfox.commerce.domain.ProductCreated
import io.dfox.commerce.domain.ProductUpdated
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.ProductEvent as DomainProductEvent

data class ProductEvent(
    val type: String,
    val productId: Uuid,
    val sequenceNumber: Int,
    val createdAt: Instant,
    val name: String,
    val description: String,
    val price: Money,
    val sku: String? = null
)

fun DomainProductEvent.toApi(): ProductEvent =
    when (this) {
        is ProductCreated ->
            ProductEvent("ProductCreated", productId, sequenceNumber, createdAt, name, description, price.toApi(), sku)
        is ProductUpdated ->
            ProductEvent("ProductUpdated", productId, sequenceNumber, createdAt, name, description, price.toApi())
    }
