package io.dfox.commerce.service.reporting

import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * A product's place in the list of sales, best seller first, which a page starts after. Products
 * often sell as many units as each other, so the ID breaks the tie, which keeps every product's
 * place distinct.
 *
 * @property unitsSold how many the product has sold
 * @property productId the product
 */
data class ProductSalesCursor(val unitsSold: Int, val productId: ProductId) {
    /** Makes a cursor from a product's sales */
    companion object {
        /**
         * Finds a product's place in the list.
         *
         * @param product the product's sales
         * @return its place
         */
        fun of(product: SoldProduct): ProductSalesCursor = ProductSalesCursor(product.unitsSold, product.productId)
    }
}
