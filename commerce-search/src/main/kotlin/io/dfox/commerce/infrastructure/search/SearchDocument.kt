package io.dfox.commerce.infrastructure.search

/**
 * What an index keeps of one thing, such as a product, under [id]. [version] increases with each
 * change to it, such as the product's sequence number, so the index can tell which is later.
 * [keywords] are matched as a whole, such as a SKU, and [text] word by word, such as a name in
 * each language. [sortKeys] place it in each of the index's orders, compared by their UTF-8 bytes,
 * with [id] breaking a tie, so whoever writes one makes keys that sort as it needs.
 */
data class SearchDocument(
    val id: String,
    val version: Long,
    val keywords: List<String>,
    val text: List<String>,
    val sortKeys: Map<String, String>
)
