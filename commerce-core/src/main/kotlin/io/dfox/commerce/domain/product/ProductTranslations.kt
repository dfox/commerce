package io.dfox.commerce.domain.product

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.product.Product.Companion.MAX_DESCRIPTION_LENGTH
import io.dfox.commerce.domain.product.Product.Companion.MAX_NAME_LENGTH
import io.dfox.commerce.validation.*
import java.util.*

/** A product's text as it was given, before it has been checked */
data class ProductTextInput(
    val name: String,
    val description: String
)

@ConsistentCopyVisibility
data class ProductText private constructor(
    val name: String,
    val description: String
) {
    companion object {
        fun of(name: String, description: String): Result<ProductText, List<ValidationError>> =
            collect(
                field("name", required(name).andThen { trimmed -> maxLength(trimmed, MAX_NAME_LENGTH) }),
                field("description", required(description).andThen { trimmed -> maxLength(trimmed, MAX_DESCRIPTION_LENGTH) }),
                ::ProductText
            )

        /** Names a product that's gone by its ID, which is always a valid name and description */
        fun forMissingProduct(productId: ProductId): ProductText =
            ProductText(productId.toString(), productId.toString())
    }
}

/**
 * A product's text in each locale. A valid product always has text in [DEFAULT_LOCALE], and every locale
 * has a language, so [Locale.ROOT] isn't one. `und` is a well-formed tag for exactly that, so this
 * is still checked after a tag has been validated.
 */
@ConsistentCopyVisibility
data class ProductTranslations private constructor(
    val byLocale: Map<Locale, ProductText>
) {
    companion object {
        val DEFAULT_LOCALE: Locale = Locale.ENGLISH

        /** For a product that's gone, which is all that can still be said about it */
        fun forMissingProduct(productId: ProductId): ProductTranslations =
            ProductTranslations(mapOf(DEFAULT_LOCALE to ProductText.forMissingProduct(productId)))

        fun default(name: String, description: String): Result<ProductTranslations, List<ValidationError>> =
            ProductText.of(name, description)
                .map { text -> ProductTranslations(mapOf(DEFAULT_LOCALE to text)) }

        /**
         * Reads each tag strictly, as [languageTag] explains, and checks its text. Every problem is
         * reported under its tag as it was given, such as `es.name`, so that whoever gave it can
         * find the text it's about. Tags that differ only in case, such as `es-MX` and `es-mx`, are
         * the same locale, so each of them is reported rather than one quietly replacing another.
         */
        fun parse(texts: Map<String, ProductTextInput>): Result<ProductTranslations, List<ValidationError>> {
            val locales = texts.keys.mapNotNull { tag -> languageTag(tag).get() }
            return collect(
                texts.map { (tag, text) ->
                    collect(
                        languageTag(tag).andThen { locale -> uniqueKey(locale, locales) },
                        ProductText.of(text.name, text.description).asOneError()
                    ) { locale, validText ->
                        locale to validText
                    }.forField(tag)
                }
            ) { byLocale -> byLocale.toMap() }
                .andThen { byLocale -> of(byLocale) }
        }

        fun of(byLocale: Map<Locale, ProductText>): Result<ProductTranslations, List<ValidationError>> {
            val errors = mutableListOf<ValidationError>()

            containsKey(byLocale, DEFAULT_LOCALE).onErr(errors::add)
            byLocale.keys.forEach { hasLanguage(it).forField(it.toLanguageTag()).onErr(errors::add) }

            return if (errors.isEmpty()) {
                Ok(ProductTranslations(byLocale))
            }
            else {
                Err(errors.toList())
            }
        }
    }

    fun defaultText(): ProductText = byLocale.getValue(DEFAULT_LOCALE)

    /**
     * The text for the best match to [preferences], or else in the default language. A region falls
     * back to its language, so `es-AR` finds `es`, as the lookup in RFC 4647 describes.
     */
    fun textFor(preferences: List<Locale.LanguageRange>): ProductText =
        Locale.lookup(preferences, byLocale.keys)?.let { byLocale[it] } ?: defaultText()
}
