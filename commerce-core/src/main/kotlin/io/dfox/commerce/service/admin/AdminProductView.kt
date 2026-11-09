package io.dfox.commerce.service.admin

import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.domain.product.Product

/** A product with its stock, as an admin sees it */
data class AdminProductView(val product: Product, val stock: StockLevel)
