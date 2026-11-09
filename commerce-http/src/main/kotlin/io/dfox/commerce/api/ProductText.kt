package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductTranslations

data class ProductText(
    val name: String,
    val description: String
)

fun ProductTranslations.toApi(): Map<String, ProductText> =
    byLocale.entries.associate { (locale, text) ->
        locale.toLanguageTag() to ProductText(text.name, text.description)
    }

/** Keyed by the tags as the client sent them, which the product checks along with the text */
fun Map<String, ProductText>.toInput(): Map<String, ProductTextInput> =
    mapValues { (_, text) -> ProductTextInput(text.name, text.description) }
