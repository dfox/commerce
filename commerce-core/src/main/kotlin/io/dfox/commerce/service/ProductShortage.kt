package io.dfox.commerce.service

import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.product.ProductTranslations

/** A product with too little stock, with its [translations] so that the message can name it */
data class ProductShortage(
    val productId: ProductId,
    val translations: ProductTranslations,
    val requested: Int,
    val available: Int
)
