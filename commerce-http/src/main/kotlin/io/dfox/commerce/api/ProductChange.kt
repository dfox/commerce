package io.dfox.commerce.api

import com.fasterxml.jackson.annotation.JsonSubTypes
import com.fasterxml.jackson.annotation.JsonTypeInfo
import java.util.Locale
import io.dfox.commerce.domain.catalog.product.ProductChange as DomainProductChange

/**
 * Something about a product that's different from an earlier version, such as the one a cart item
 * was added at, in the reader's language. As with [ApiError], the client owns the wording. The
 * annotations let a reader, such as ServerTest, read a list of them back, and don't change what's
 * written.
 *
 * @property type a stable name for which change it is
 */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.EXISTING_PROPERTY, property = "type")
@JsonSubTypes(
    JsonSubTypes.Type(ProductChange.PriceChanged::class, name = "PRICE_CHANGED"),
    JsonSubTypes.Type(ProductChange.NameChanged::class, name = "NAME_CHANGED"),
    JsonSubTypes.Type(ProductChange.DescriptionChanged::class, name = "DESCRIPTION_CHANGED")
)
sealed class ProductChange(val type: String) {
    /**
     * The price changed.
     *
     * @property from what it was
     * @property to what it is now
     */
    data class PriceChanged(val from: Money, val to: Money): ProductChange("PRICE_CHANGED")

    /**
     * The name changed.
     *
     * @property from what it was
     * @property to what it is now
     */
    data class NameChanged(val from: String, val to: String): ProductChange("NAME_CHANGED")

    /**
     * The description changed.
     *
     * @property from what it was
     * @property to what it is now
     */
    data class DescriptionChanged(val from: String, val to: String): ProductChange("DESCRIPTION_CHANGED")
}

/**
 * Maps a change to a product for someone reading in [languages]. Text that only changed in another
 * language isn't a change to them, so it's left out.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return each [ProductChange], which is none if only text in another language changed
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
