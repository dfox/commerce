package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.Money

/**
 * A difference between two versions of a product, as [Product.changesSince] finds it. Text is
 * compared in every language at once, because which language matters depends on who's reading.
 */
sealed interface ProductChange {
    data class PriceChanged(val from: Money, val to: Money): ProductChange

    data class TranslationsChanged(val from: ProductTranslations, val to: ProductTranslations): ProductChange
}
