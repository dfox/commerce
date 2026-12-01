package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.validation.*
import java.util.Locale

/**
 * An attribute's name in each language. Like a product's text, it always has a name in
 * [ProductTranslations.DEFAULT_LOCALE].
 *
 * @property byLocale the name for each locale, every one of which has a language
 */
@ConsistentCopyVisibility
data class AttributeNames private constructor(
    val byLocale: Map<Locale, String>
) {
    /** Makes names from input */
    companion object {
        /** The most characters a name may have */
        const val MAX_LENGTH = 100

        /**
         * Reads each tag strictly and checks its name, reporting every problem under its tag as it
         * was given, as [ProductTranslations.parse] does.
         *
         * @param names the name for each language tag, such as `es`
         * @return the names, or every [ValidationError] found, each under its tag
         */
        fun parse(names: Map<String, String>): Result<AttributeNames, List<ValidationError>> {
            val locales = names.keys.mapNotNull { tag -> languageTag(tag).get() }
            return collect(
                names.map { (tag, name) ->
                    collect(
                        languageTag(tag).andThen { locale -> uniqueKey(locale, locales) },
                        required(name).andThen { trimmed -> maxLength(trimmed, MAX_LENGTH) }
                    ) { locale, validName ->
                        locale to validName
                    }.forField(tag)
                }
            ) { byLocale -> byLocale.toMap() }
                .andThen { byLocale -> of(byLocale) }
        }

        /**
         * Makes names from ones already checked.
         *
         * @param byLocale the name for each locale
         * @return the names, or every [ValidationError] found, such as no name in the default
         * locale or a locale with no language
         */
        fun of(byLocale: Map<Locale, String>): Result<AttributeNames, List<ValidationError>> {
            val errors = mutableListOf<ValidationError>()

            containsKey(byLocale, ProductTranslations.DEFAULT_LOCALE).onErr(errors::add)
            byLocale.keys.forEach { hasLanguage(it).forField(it.toLanguageTag()).onErr(errors::add) }

            return if (errors.isEmpty()) {
                Ok(AttributeNames(byLocale))
            }
            else {
                Err(errors.toList())
            }
        }
    }

    /**
     * Finds the name in the default locale, which every attribute has.
     *
     * @return the name in [ProductTranslations.DEFAULT_LOCALE]
     */
    fun defaultName(): String = byLocale.getValue(ProductTranslations.DEFAULT_LOCALE)

    /**
     * Finds the name a reader should see, as [ProductTranslations.textFor] finds a product's text.
     *
     * @param preferences the reader's languages, best first
     * @return the name for the best match to [preferences], or else in the default locale
     */
    fun nameFor(preferences: List<Locale.LanguageRange>): String =
        Locale.lookup(preferences, byLocale.keys)?.let { byLocale[it] } ?: defaultName()
}
