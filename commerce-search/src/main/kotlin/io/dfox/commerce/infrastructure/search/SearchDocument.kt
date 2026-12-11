package io.dfox.commerce.infrastructure.search

import java.util.Locale

/**
 * What an index keeps of one thing, such as a product.
 *
 * @property id the thing's ID, which breaks a tie between documents with the same sort key
 * @property versions the version of each thing it's made from, by name, such as a product's and its
 * family's, each of which only goes up, so the index can tell whether it's behind what it has. A
 * name stands for one thing, so a product's family is named by its ID, and a document made with
 * another family isn't compared on it
 * @property keywords what's matched as a whole, such as a SKU
 * @property text what's matched word by word, such as a name, in each language it's written in, so
 * the index can read each by its language's rules
 * @property sortKeys its key in each of the index's orders, compared by their UTF-8 bytes, so
 * whoever writes one makes keys that sort as it needs
 * @property facets the values it has for each field that a search can be narrowed by, such as a
 * color, which are compared exactly
 * @property body longer text that's matched by its words too, but only by those that say
 * something, and ranks below [text], such as a description, in each language it's written in
 * @property group what documents that are versions of one thing share, such as a family's
 * products, which a grouped search gives one of, where a document of its own has its ID. A group's
 * documents must have the same key for each sort it's listed by.
 */
data class SearchDocument(
    val id: String,
    val versions: Map<String, Long>,
    val keywords: List<String>,
    val text: Map<Locale, List<String>>,
    val sortKeys: Map<String, String>,
    val facets: Map<String, Set<String>> = emptyMap(),
    val body: Map<Locale, List<String>> = emptyMap(),
    val group: String = id
)
