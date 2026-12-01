package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.catalog.published.ProductTranslations
import java.util.Locale

/**
 * A language that lists of products can be ordered in, which is one the shop is written in. Names
 * differ between languages, so the search keeps an order for each. A service is given one to pass
 * on to the search, and never reads text in it.
 *
 * @property locale the language's locale
 */
enum class SortLanguage(val locale: Locale) {
    /** English, the default */
    ENGLISH(ProductTranslations.DEFAULT_LOCALE),

    /** Spanish */
    SPANISH(Locale.forLanguageTag("es"));

    /**
     * Finds the name that places a product in this language's order.
     *
     * @param translations the product's text
     * @return the name a reader in this language sees
     */
    fun nameIn(translations: ProductTranslations): String =
        translations.textFor(listOf(Locale.LanguageRange(locale.toLanguageTag()))).name

    /** Finds the language for a reader */
    companion object {
        /**
         * Finds the language a reader's list should be in, as product text is chosen. A region falls
         * back to its language, so `es-AR` gets Spanish.
         *
         * @param preferences the reader's languages, best first
         * @return the best match to [preferences], or else English
         */
        fun of(preferences: List<Locale.LanguageRange>): SortLanguage =
            Locale.lookup(preferences, entries.map { it.locale })
                ?.let { locale -> entries.first { it.locale == locale } }
                ?: ENGLISH
    }
}
