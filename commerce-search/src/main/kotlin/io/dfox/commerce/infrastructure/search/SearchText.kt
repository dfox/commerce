package io.dfox.commerce.infrastructure.search

import java.text.Normalizer
import java.util.Locale

/**
 * How every index reads text, so that they all match the same documents. A server's index keeps
 * what this makes and compares it as it is, rather than analysing the text itself.
 */
object SearchText {
    private val ACCENTS = Regex("\\p{M}+")
    private val BETWEEN_WORDS = Regex("[^\\p{L}\\p{N}]+")

    /**
     * [text] without case or accents, and with compatibility characters such as `ﬁ` spelled out,
     * so that `Lámpara` and `LAMPARA` are the same. Case is folded without a locale, so it's the
     * same on every machine.
     */
    fun normalize(text: String): String =
        Normalizer.normalize(text, Normalizer.Form.NFKD)
            .replace(ACCENTS, "")
            .lowercase(Locale.ROOT)
            .trim()

    /** The words of [text], normalized, split wherever there's something other than a letter or digit */
    fun words(text: String): Set<String> =
        normalize(text).split(BETWEEN_WORDS).filter { it.isNotEmpty() }.toSet()
}
