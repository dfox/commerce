package io.dfox.commerce.api

import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Product as DomainProduct

data class Product(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val available: Int
)

fun DomainProduct.toApi(available: Int): Product =
    Product(id, sku, name, description, price.toApi(), available)
