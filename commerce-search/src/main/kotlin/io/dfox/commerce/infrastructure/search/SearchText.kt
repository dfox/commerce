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

    /**
     * Words so common that they say nothing about what a text is about, in English and Spanish, the
     * languages the shop is written in, normalized. The bits of a contraction, such as the `ll` of
     * `you'll`, are here too, since [words] splits them off.
     */
    private val STOP_WORDS = setOf(
        "a", "an", "and", "are", "as", "at", "be", "but", "by", "can", "d", "for", "from", "has", "have", "if",
        "in", "into", "is", "it", "its", "ll", "m", "more", "no", "not", "of", "on", "or", "re", "s", "so",
        "than", "that", "the", "their", "them", "then", "this", "to", "too", "up", "ve", "very", "was", "what",
        "when", "which", "will", "with", "you", "your",
        "al", "como", "con", "de", "del", "e", "el", "en", "es", "esta", "este", "la", "las", "le", "lo", "los",
        "mas", "muy", "ni", "o", "para", "pero", "por", "que", "se", "sin", "son", "su", "sus", "te", "tu",
        "u", "un", "una", "unas", "unos", "y", "ya"
    )

    /**
     * The shortest word of a query that matches the start of a word of a body, such as `pan` in
     * `pans`. A shorter one, such as `tv`, must be the whole word, or almost every body would match.
     */
    const val MIN_BODY_PREFIX = 3

    /** The words of [text], normalized, split wherever there's something other than a letter or digit */
    fun words(text: String): Set<String> =
        normalize(text).split(BETWEEN_WORDS).filter { it.isNotEmpty() }.toSet()

    /** The [words] of [text] that say something about it, without the stop words */
    fun bodyWords(text: String): Set<String> = words(text) - STOP_WORDS

    /** Whether [queryWord] matches [bodyWord], as the start of it if it's long enough, or else the whole of it */
    fun matchesBodyWord(queryWord: String, bodyWord: String): Boolean =
        if (queryWord.length >= MIN_BODY_PREFIX) bodyWord.startsWith(queryWord) else bodyWord == queryWord
}
