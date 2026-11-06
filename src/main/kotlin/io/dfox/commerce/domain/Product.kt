package io.dfox.commerce.domain

import kotlin.uuid.Uuid

data class Product(
    val id: Uuid,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money
)