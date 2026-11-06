package io.dfox.commerce.api

import io.dfox.commerce.domain.StockLevel
import io.dfox.commerce.service.ProductWithStock
import kotlin.uuid.Uuid

data class Stock(
    val onHand: Int,
    val reserved: Int,
    val available: Int
)

/** What an admin sees of a product. [version] is sent back with a change to it. */
data class AdminProduct(
    val id: Uuid,
    val version: Int,
    val sku: String,
    val name: String,
    val description: String,
    val price: Money,
    val stock: Stock
)

/** [priceAmount] is in the store currency's smallest unit, such as cents. */
data class CreateProduct(
    val sku: String,
    val name: String,
    val description: String,
    val priceAmount: Long
)

/** [version] is the one that was read, and [priceAmount] is as in [CreateProduct]. */
data class UpdateProduct(
    val version: Int,
    val name: String,
    val description: String,
    val priceAmount: Long
)

data class ChangeStock(val quantity: Int)

fun StockLevel.toApi(): Stock = Stock(onHand, reserved, available)

fun ProductWithStock.toApi(): AdminProduct =
    AdminProduct(
        product.id,
        product.version,
        product.sku,
        product.name,
        product.description,
        product.price.toApi(),
        stock.toApi()
    )
