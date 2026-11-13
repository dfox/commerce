package io.dfox.commerce.service.catalog.search

import io.dfox.commerce.domain.catalog.published.ProductTranslations
import java.util.Locale

/**
 * A language that lists of products can be ordered in, which is one the shop is written in. Names
 * differ between languages, so the search keeps an order for each. A service is given one to pass
 * on to the search, and never reads text in it.
 */
enum class SortLanguage(val locale: Locale) {
    ENGLISH(ProductTranslations.DEFAULT_LOCALE),
    SPANISH(Locale.forLanguageTag("es"));

    /** The name a reader in this language sees, which is the one that places a product in its order */
    fun nameIn(translations: ProductTranslations): String =
        translations.textFor(listOf(Locale.LanguageRange(locale.toLanguageTag()))).name

    companion object {
        /**
         * The best match to [preferences], or else the default language, as product text is chosen.
         * A region falls back to its language, so `es-AR` gets Spanish.
         */
        fun of(preferences: List<Locale.LanguageRange>): SortLanguage =
            Locale.lookup(preferences, entries.map { it.locale })
                ?.let { locale -> entries.first { it.locale == locale } }
                ?: ENGLISH
    }
}
