package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * A product's place in the list of sales, best seller first. Products often sell as many units as
 * each other, so the ID breaks the tie, which keeps every product's place distinct.
 */
data class ProductSalesCursor(val unitsSold: Int, val productId: ProductId) {
    companion object {
        fun of(product: SoldProduct): ProductSalesCursor = ProductSalesCursor(product.unitsSold, product.productId)
    }
}
