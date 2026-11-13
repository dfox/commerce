package io.dfox.commerce.service.catalog.search

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.maxLength

/**
 * What someone typed to find products. It matches a product whose SKU it starts, or each of whose
 * words starts a word of one of the product's names, ignoring case and accents. Failing that, it
 * matches a product if each of its words, leaving out common ones such as "the", starts a word of
 * a name or matches a word of a description. A blank query matches every product.
 */
@JvmInline
value class ProductQuery private constructor(val text: String) {
    override fun toString() = text

    companion object {
        // Longer than any name, so a pasted name is never refused
        const val MAX_LENGTH = 200

        /** The query that matches every product, for a list with nothing typed */
        val EVERY = ProductQuery("")

        fun of(text: String): Result<ProductQuery, ValidationError> =
            maxLength(text, MAX_LENGTH).map(::ProductQuery)
    }
}
