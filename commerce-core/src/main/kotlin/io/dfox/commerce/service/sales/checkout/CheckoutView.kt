package io.dfox.commerce.service.sales.checkout

import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * A checkout with its products, for showing it.
 *
 * @property checkout the checkout, whose prices are the ones it fixed
 * @property products the products it's buying that still exist, so a line can be missing its
 * product
 */
data class CheckoutView(val checkout: Checkout, val products: Map<ProductId, Product>)
