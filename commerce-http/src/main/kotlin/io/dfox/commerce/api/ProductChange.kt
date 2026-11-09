package io.dfox.commerce.api

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.util.Locale
import io.dfox.commerce.domain.catalog.product.ProductChange as DomainProductChange

/**
 * Something about a product that's different from an earlier version, such as the one a cart item
 * was added at, in the reader's language.
 * As with [ApiError], [type] is stable and the client owns the wording. The annotations let a
 * reader, such as ServerTest, read a list of them back, and don't change what's written.
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(ProductChange.PriceChanged::class, name = "PRICE_CHANGED"),
    JsonSubTypes.Type(ProductChange.NameChanged::class, name = "NAME_CHANGED"),
    JsonSubTypes.Type(ProductChange.DescriptionChanged::class, name = "DESCRIPTION_CHANGED")
)
sealed class ProductChange(val type: String) {
    data class PriceChanged(val from: Money, val to: Money): ProductChange("PRICE_CHANGED")

    data class NameChanged(val from: String, val to: String): ProductChange("NAME_CHANGED")

    data class DescriptionChanged(val from: String, val to: String): ProductChange("DESCRIPTION_CHANGED")
}

/**
 * The changes as someone reading in [languages] would see them. Text that only changed in another
 * language isn't a change to them, so it's left out.
 */
fun DomainProductChange.toApi(languages: List<Locale.LanguageRange>): List<ProductChange> =
    when (this) {
        is DomainProductChange.PriceChanged ->
            listOf(ProductChange.PriceChanged(from.toApi(), to.toApi()))
        is DomainProductChange.TranslationsChanged -> {
            val before = from.textFor(languages)
            val after = to.textFor(languages)
            listOfNotNull(
                if (before.name != after.name) ProductChange.NameChanged(before.name, after.name) else null,
                if (before.description != after.description) {
                    ProductChange.DescriptionChanged(before.description, after.description)
                }
                else {
                    null
                }
            )
        }
    }
