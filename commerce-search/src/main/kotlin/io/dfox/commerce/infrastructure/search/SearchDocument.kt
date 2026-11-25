package io.dfox.commerce.infrastructure.search

/**
 * What an index keeps of one thing, such as a product, under [id]. [version] increases with each
 * change to it, such as the product's sequence number, so the index can tell which is later.
 * [keywords] are matched as a whole, such as a SKU, and [text] word by word, such as a name in
 * each language. [body] is longer text that's matched by its words too, but only by those that
 * say something, and ranks below [text], such as a description in each language. [sortKeys] place it in each of the index's orders, compared by their UTF-8 bytes,
 * with [id] breaking a tie, so whoever writes one makes keys that sort as it needs. [facets] are
 * the values it has for each field that a search can be narrowed by, such as a color, which are
 * compared exactly. [group] is shared by documents that are versions of one thing, such as a
 * family's products, which a grouped search gives one of. A document of its own has its ID as its
 * group. A group's documents must have the same key for each sort it's listed by.
 */
data class SearchDocument(
    val id: String,
    val version: Long,
    val keywords: List<String>,
    val text: List<String>,
    val sortKeys: Map<String, String>,
    val facets: Map<String, Set<String>> = emptyMap(),
    val body: List<String> = emptyList(),
    val group: String = id
)
