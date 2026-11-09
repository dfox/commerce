package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.inventory.StockLevel
import io.dfox.commerce.domain.catalog.product.Product

/** A product with its stock, as an admin sees it */
data class AdminProductView(val product: Product, val stock: StockLevel)
