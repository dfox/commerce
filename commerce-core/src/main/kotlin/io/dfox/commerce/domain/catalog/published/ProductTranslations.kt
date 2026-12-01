package io.dfox.commerce.domain.catalog.published

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.catalog.product.Product.Companion.MAX_DESCRIPTION_LENGTH
import io.dfox.commerce.domain.catalog.product.Product.Companion.MAX_NAME_LENGTH
import io.dfox.commerce.validation.*
import java.util.*

/**
 * A product's text as it was given, before it has been checked.
 *
 * @property name the product's name
 * @property description what it is
 */
data class ProductTextInput(
    val name: String,
    val description: String
)

/**
 * A product's text in one language.
 *
 * @property name the product's name
 * @property description what it is
 */
@ConsistentCopyVisibility
data class ProductText private constructor(
    val name: String,
    val description: String
) {
    /** Makes text from input */
    companion object {
        /**
         * Makes text from input, which must have both a name and a description, each within its
         * limit.
         *
         * @param name the product's name
         * @param description what it is
         * @return the text, with the spaces at either end removed, or every [ValidationError] found
         */
        fun of(name: String, description: String): Result<ProductText, List<ValidationError>> =
            collect(
                field(ProductText::name, required(name).andThen { maxLength(it, MAX_NAME_LENGTH) }),
                field(ProductText::description, required(description).andThen { maxLength(it, MAX_DESCRIPTION_LENGTH) }),
                ::ProductText
            )
    }
}

/**
 * A product's text in each language it's written in. It always has text in [DEFAULT_LOCALE], which
 * a reader is shown when there's none in their language.
 *
 * @property byLocale the text for each locale. Every locale has a language, so [Locale.ROOT] isn't
 * one. `und` is a well-formed tag for exactly that, so this is still checked after a tag has been
 * validated.
 */
@ConsistentCopyVisibility
data class ProductTranslations private constructor(
    val byLocale: Map<Locale, ProductText>
) {
    /** Makes translations from input */
    companion object {
        /** The locale every product has text in, and the one shown when a reader's has none */
        val DEFAULT_LOCALE: Locale = Locale.ENGLISH

        /**
         * Makes translations with text in the default locale only.
         *
         * @param name the product's name
         * @param description what it is
         * @return the translations, or every [ValidationError] found in the text
         */
        fun default(name: String, description: String): Result<ProductTranslations, List<ValidationError>> =
            ProductText.of(name, description)
                .map { text -> ProductTranslations(mapOf(DEFAULT_LOCALE to text)) }

        /**
         * Reads each tag strictly, as [languageTag] explains, and checks its text. Every problem is
         * reported under its tag as it was given, such as `es.name`, so that whoever gave it can
         * find the text it's about. Tags that differ only in case, such as `es-MX` and `es-mx`, are
         * the same locale, so each of them is reported rather than one quietly replacing another.
         *
         * @param texts the text for each language tag, such as `es-MX`
         * @return the translations, or every [ValidationError] found, each under its tag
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

        /**
         * Makes translations from text that's already been checked.
         *
         * @param byLocale the text for each locale
         * @return the translations, or every [ValidationError] found, such as no text in
         * [DEFAULT_LOCALE] or a locale with no language
         */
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

    /**
     * Turns the text back into input, for another product, or a family, to check again.
     *
     * @return the text for each language tag
     */
    fun toInput(): Map<String, ProductTextInput> =
        byLocale.entries.associate { (locale, text) ->
            locale.toLanguageTag() to ProductTextInput(text.name, text.description)
        }

    /**
     * Finds the text in the default locale, which every product has.
     *
     * @return the text in [DEFAULT_LOCALE]
     */
    fun defaultText(): ProductText = byLocale.getValue(DEFAULT_LOCALE)

    /**
     * Finds the text a reader should see. A region falls back to its language, so `es-AR` finds
     * `es`, as the lookup in RFC 4647 describes.
     *
     * @param preferences the reader's languages, best first, as `Accept-Language` gives them
     * @return the text for the best match to [preferences], or else in the default locale
     */
    fun textFor(preferences: List<Locale.LanguageRange>): ProductText =
        Locale.lookup(preferences, byLocale.keys)?.let { byLocale[it] } ?: defaultText()
}
