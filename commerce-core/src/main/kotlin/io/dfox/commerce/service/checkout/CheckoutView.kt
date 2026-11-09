package io.dfox.commerce.service.checkout

import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.product.Product
import io.dfox.commerce.domain.product.ProductId

/**
 * A checkout with its products, for showing it. Prices come from [reservation], which fixed them.
 * [products] holds those that still exist, so a line can be missing its product.
 */
data class CheckoutView(val reservation: Reservation, val products: Map<ProductId, Product>)
