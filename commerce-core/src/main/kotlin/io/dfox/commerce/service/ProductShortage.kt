package io.dfox.commerce.service

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations

/**
 * A product with too little stock for what was asked.
 *
 * @property productId the product
 * @property translations its text, so that the message can name it
 * @property requested how many were asked for
 * @property available how many are available
 */
data class ProductShortage(
    val productId: ProductId,
    val translations: ProductTranslations,
    val requested: Int,
    val available: Int
)
