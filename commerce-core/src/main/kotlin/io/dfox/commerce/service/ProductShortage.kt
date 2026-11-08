package io.dfox.commerce.service

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.product.ProductTranslations

/** [translations] is null if the product is gone, which still doesn't stop this being reported. */
data class ProductShortage(
    val productId: ProductId,
    val translations: ProductTranslations?,
    val requested: Int,
    val available: Int
)
