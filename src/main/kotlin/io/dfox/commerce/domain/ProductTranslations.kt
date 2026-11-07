package io.dfox.commerce.domain

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.Product.Companion.MAX_DESCRIPTION_LENGTH
import io.dfox.commerce.domain.Product.Companion.MAX_NAME_LENGTH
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
                notBlank(name).andThen { maxLength(name, MAX_NAME_LENGTH) }.forField("name"),
                maxLength(description, MAX_DESCRIPTION_LENGTH).forField("description")
            ) { validName, validDescription ->
                ProductText(validName, validDescription)
            }
    }
}

/**
 * A product's text in each locale. A valid product always has text in [DEFAULT], and every locale
 * has a language, so [Locale.ROOT] isn't one. `und` is a well-formed tag for exactly that, so this
 * is still checked after a tag has been validated.
 */
@ConsistentCopyVisibility
data class ProductTranslations private constructor(
    val byLocale: Map<Locale, ProductText>
) {
    companion object {
        /** The store's language, which every product has text in */
        val DEFAULT: Locale = Locale.ENGLISH

        fun default(name: String, description: String): Result<ProductTranslations, List<ValidationError>> =
            ProductText.of(name, description)
                .map { text -> ProductTranslations(mapOf(DEFAULT to text)) }

        /**
         * Reads each tag strictly, as [languageTag] explains, and checks its text. Every problem is
         * reported under its tag as it was given, such as `es.name`, so that whoever gave it can
         * find the text it's about.
         */
        fun parse(texts: Map<String, ProductTextInput>): Result<ProductTranslations, List<ValidationError>> =
            collect(
                texts.map { (tag, text) ->
                    collect(
                        languageTag(tag),
                        ProductText.of(text.name, text.description).asOneError()
                    ) { locale, validText ->
                        locale to validText
                    }.forField(tag)
                }
            ) { byLocale ->
                byLocale.toMap()
            }.andThen { byLocale -> of(byLocale) }

        fun of(byLocale: Map<Locale, ProductText>): Result<ProductTranslations, List<ValidationError>> {
            val errors = mutableListOf<ValidationError>()

            containsKey(byLocale, DEFAULT).onErr(errors::add)
            byLocale.keys.forEach { hasLanguage(it).forField(it.toLanguageTag()).onErr(errors::add) }

            return if (errors.isEmpty()) {
                Ok(ProductTranslations(byLocale))
            }
            else {
                Err(errors.toList())
            }
        }
    }

    fun defaultText(): ProductText = byLocale.getValue(DEFAULT)

    /**
     * The text for the best match to [preferences], or else in the default language. A region falls
     * back to its language, so `es-AR` finds `es`, as the lookup in RFC 4647 describes.
     */
    fun textFor(preferences: List<Locale.LanguageRange>): ProductText =
        Locale.lookup(preferences, byLocale.keys)?.let { byLocale[it] } ?: defaultText()
}
