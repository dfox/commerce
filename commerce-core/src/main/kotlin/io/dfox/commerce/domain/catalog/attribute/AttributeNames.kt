package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.*
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.validation.*
import java.util.Locale

/**
 * An attribute's name in each locale. Like a product's text, it always has a name in
 * [ProductTranslations.DEFAULT_LOCALE], and every locale has a language.
 */
@ConsistentCopyVisibility
data class AttributeNames private constructor(
    val byLocale: Map<Locale, String>
) {
    companion object {
        const val MAX_LENGTH = 100

        /**
         * Reads each tag strictly and checks its name, reporting every problem under its tag as it
         * was given, as [ProductTranslations.parse] does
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

    fun defaultName(): String = byLocale.getValue(ProductTranslations.DEFAULT_LOCALE)

    /** The name for the best match to [preferences], or else in the default language, as for a product's text */
    fun nameFor(preferences: List<Locale.LanguageRange>): String =
        Locale.lookup(preferences, byLocale.keys)?.let { byLocale[it] } ?: defaultName()
}
