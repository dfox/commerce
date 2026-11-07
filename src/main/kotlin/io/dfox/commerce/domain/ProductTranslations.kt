package io.dfox.commerce.domain

/** A language tag such as `en` or `es-MX`. Tags ignore case, so they're kept in lower case. */
@ConsistentCopyVisibility
data class Language private constructor(val tag: String) {
    companion object {
        /** The store's language, which every product has text in */
        val DEFAULT = of("en")

        private val FORMAT = Regex("[a-z]{2,3}(-[a-z0-9]{2,8})*")

        fun of(tag: String) = Language(tag.lowercase())
    }

    val isValid: Boolean
        get() = FORMAT.matches(tag)

    /** The language without its region, so `es` for `es-mx` */
    val base: Language
        get() = Language(tag.substringBefore('-'))

    // This is also what a map of these looks like as JSON
    override fun toString() = tag
}

data class ProductText(val name: String, val description: String)

/** A product's text in each language. A valid product always has text in [Language.DEFAULT]. */
data class ProductTranslations(val byLanguage: Map<Language, ProductText>) {
    companion object {
        fun default(name: String, description: String) =
            ProductTranslations(mapOf(Language.DEFAULT to ProductText(name, description)))
    }

    fun defaultText(): ProductText = byLanguage.getValue(Language.DEFAULT)

    /** The text for the first of [preferences] that has any, or else in the default language */
    fun textFor(preferences: List<Language>): ProductText =
        preferences.firstNotNullOfOrNull { language -> byLanguage[language] ?: byLanguage[language.base] }
            ?: defaultText()
}
