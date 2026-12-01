package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductTranslations

/**
 * A product's text in one language.
 *
 * @property name its name
 * @property description its description
 */
data class ProductText(
    val name: String,
    val description: String
)

/**
 * Maps a product's text for clients.
 *
 * @return its text in each language, by language tag
 */
fun ProductTranslations.toApi(): Map<String, ProductText> =
    byLocale.entries.associate { (locale, text) ->
        locale.toLanguageTag() to ProductText(text.name, text.description)
    }

/**
 * Turns a request's text into what a product is made or changed with.
 *
 * @return the text, keyed by the tags as the client sent them, which the product checks along with
 * the text
 */
fun Map<String, ProductText>.toInput(): Map<String, ProductTextInput> =
    mapValues { (_, text) -> ProductTextInput(text.name, text.description) }
