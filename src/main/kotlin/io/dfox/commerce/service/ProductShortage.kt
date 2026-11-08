package io.dfox.commerce.service

import io.dfox.commerce.domain.product.ProductTranslations
import kotlin.uuid.Uuid

/** [translations] is null if the product is gone, which still doesn't stop this being reported. */
data class ProductShortage(
    val productId: Uuid,
    val translations: ProductTranslations?,
    val requested: Int,
    val available: Int
)
