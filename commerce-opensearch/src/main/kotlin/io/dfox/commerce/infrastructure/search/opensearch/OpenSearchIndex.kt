package io.dfox.commerce.infrastructure.search.opensearch

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ArrayNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.dfox.commerce.infrastructure.search.FacetCount
import io.dfox.commerce.infrastructure.search.SearchCursor
import io.dfox.commerce.infrastructure.search.SearchDocument
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.SearchPage
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import java.util.Locale

/**
 * An index on OpenSearch. OpenSearch analyses each document's text and body by its language, with
 * a field for English, one for Spanish and one for every other language. Each field keeps the start of
 * every word, so a word that's still being typed matches, and a language with a stemmer keeps each
 * word's stem too, so `lamps` matches "lamp". A query matches word by word, each word in any
 * language. Keywords are compared whole, ignoring case and accents. Each order is a keyword field
 * under `sorts`, which OpenSearch sorts by its bytes. A document's rank is its score: each way of
 * matching is a constant score of its rank, and a document takes the best of them, so a list is
 * sorted by score, then by the order's field.
 *
 * A document is written with its version as an external version, `external_gte`, so OpenSearch
 * itself refuses one older than it has, and a refusal is what was meant to happen. Writes don't
 * wait for the index to refresh, which it does every second, so a search sees them within a second
 * unless [refresh] is called.
 *
 * Facets are nested documents, each a field and a value, so that each facet's values can be
 * counted on their own, and a filter on one facet only matches values of that facet.
 *
 * A grouped search collapses each group's hits into one. A group can have hits at both ranks, and
 * a page that starts after the first would collapse only what's left, and give the group again. So
 * a grouped page drops any group it finds by its body that also has a match by its text, which an
 * earlier page gave. The page's place is part of its query, rather than a `search_after`, which
 * can't be relied on with a collapse.
 *
 * The index is made the first time it's used, with a mapping that refuses any field it doesn't
 * list. Its orders are added to the mapping each time, so a new one can be added, though the
 * documents written before it have no key for it until the index is rebuilt.
 *
 * @param config where OpenSearch is, and the index's name
 * @property sorts the orders the index lists documents in
 */
class OpenSearchIndex(
    config: OpenSearchConfig,
    override val sorts: Set<String>
) : SearchIndex, AutoCloseable {

    private val base = config.url.trimEnd('/') + "/" + config.index

    private val client = HttpClient.newHttpClient()

    private val json = jacksonObjectMapper()

    private val creating = Mutex()

    /** Whether the index is known to exist, which is only touched under the lock */
    private var created = false

    /**
     * Writes the documents in one bulk request, each with its version as an external version, so
     * OpenSearch itself refuses one older than it has.
     */
    override suspend fun putAll(documents: Collection<SearchDocument>) {
        documents.forEach { document ->
            if (document.sortKeys.keys != sorts) {
                throw IllegalArgumentException("${document.id} has sort keys for ${document.sortKeys.keys}, not $sorts")
            }
        }
        if (documents.isEmpty()) {
            return
        }
        ensureCreated()
        // The bulk API takes a line saying what to do, then the document, for each one
        val body = documents.joinToString(separator = "\n", postfix = "\n") { document ->
            val action = json.createObjectNode().set<JsonNode>(
                "index",
                json.createObjectNode()
                    .put("_id", document.id)
                    .put("version", document.version)
                    .put("version_type", "external_gte")
            )
            json.writeValueAsString(action) + "\n" + json.writeValueAsString(sourceOf(document))
        }
        val response = send("POST", "/_bulk", body, contentType = "application/x-ndjson")
        val failed = response.path("items").mapNotNull { item -> item.path("index").path("error").takeUnless { it.isMissingNode } }
            .filterNot { error -> error.path("type").asText() == VERSION_CONFLICT }
        if (failed.isNotEmpty()) {
            throw IllegalStateException("OpenSearch refused documents: $failed")
        }
    }

    /**
     * Searches with a query that scores each document by its rank, sorted by score, then by the
     * order's field, then by ID.
     */
    override suspend fun find(
        text: String,
        sort: String,
        after: SearchCursor?,
        limit: Int,
        filters: Map<String, Set<String>>,
        grouped: Boolean
    ): SearchPage {
        if (sort !in sorts) {
            throw IllegalArgumentException("Not one of the index's sorts: $sort")
        }
        if (limit < 1) {
            throw IllegalArgumentException("A page must hold at least one document, not $limit")
        }
        ensureCreated()
        if (grouped) {
            return findGroups(text, sort, after, limit, filters)
        }
        val search = json.createObjectNode()
            .put("size", limit + 1)
            .put("_source", false)
            .set<ObjectNode>("query", filtered(queryOf(text), filters))
            .set<ObjectNode>(
                "sort",
                json.createArrayNode().add(
                    json.createObjectNode().put("_score", "desc")
                ).add(ascending("sorts.$sort")).add(ascending("id"))
            )
        after?.let { search.set<ObjectNode>(
            "search_after", json.createArrayNode()
                .add(it.rank)
                .add(it.sortKey)
                .add(it.id)
        )}

        val hits = send("POST", "/_search", json.writeValueAsString(search)).path("hits").path("hits")
            .map { hit ->
                val (score, key, id) = hit.path("sort").toList()
                SearchCursor(rank = score.asDouble().toInt(), sortKey = key.asText(), id = id.asText())
            }
        return if (hits.size > limit) {
            SearchPage(hits.take(limit).map { it.id }, hits[limit - 1])
        }
        else {
            SearchPage(hits.map { it.id }, null)
        }
    }

    private suspend fun findGroups(
        text: String,
        sort: String,
        after: SearchCursor?,
        limit: Int,
        filters: Map<String, Set<String>>
    ): SearchPage {
        // One more than a page, to know whether there's another
        val wanted = limit + 1
        val found = mutableListOf<GroupHit>()
        var place = after
        do {
            val hits = groupsAfter(
                text,
                sort,
                place,
                wanted,
                filters
            )
            // With no place, one collapse saw every hit, so it took each group's best
            found += if (place == null) hits else withoutEarlierGroups(hits, text, filters)
            place = hits.lastOrNull()?.place
        } while (found.size < wanted && hits.size == wanted)

        val page = found.take(limit)
        return SearchPage(page.map { it.id }, if (found.size > limit) page.last().place else null)
    }

    /** Up to [size] groups with hits after [place], each with the best of those hits */
    private suspend fun groupsAfter(
        text: String,
        sort: String,
        place: SearchCursor?,
        size: Int,
        filters: Map<String, Set<String>>
    ): List<GroupHit> {
        val search = json.createObjectNode()
            .put("size", size)
            .put("_source", false)
            .set<ObjectNode>("query", filtered(queryOf(text, sort, place), filters))
            .set<ObjectNode>("collapse", json.createObjectNode().put("field", "group"))
            .set<ObjectNode>(
                "sort",
                json.createArrayNode().add(
                    json.createObjectNode().put("_score", "desc")
                ).add(ascending("sorts.$sort")).add(ascending("group"))
            )
        return send("POST", "/_search", json.writeValueAsString(search)).path("hits").path("hits").map { hit ->
            val (score, key, group) = hit.path("sort").toList()
            GroupHit(hit.path("_id").asText(), SearchCursor(score.asDouble().toInt(), key.asText(), group.asText()))
        }
    }

    /** [hits] without those found by their body whose group [text] also matches by its text, so was given already */
    private suspend fun withoutEarlierGroups(
        hits: List<GroupHit>,
        text: String,
        filters: Map<String, Set<String>>
    ): List<GroupHit> {
        val byBody = hits.filter { it.place.rank == SearchIndex.BODY_RANK }.map { it.place.id }
        if (byBody.isEmpty()) {
            return hits
        }
        val inGroups = json.createObjectNode().set<ObjectNode>(
            "terms",
            json.createObjectNode().set("group", json.valueToTree(byBody))
        )
        val matches = allOf(json.createArrayNode().add(inGroups).add(byText(text.trim(), wordsOf(text))))
        val search = json.createObjectNode()
            .put("size", byBody.size)
            .put("_source", false)
            .set<ObjectNode>("query", filtered(matches, filters))
            .set<ObjectNode>("collapse", json.createObjectNode().put("field", "group"))
            .set<ObjectNode>("sort", json.createArrayNode().add(ascending("group")))
        val earlier = send("POST", "/_search", json.writeValueAsString(search)).path("hits").path("hits")
            .map { hit -> hit.path("sort").first().asText() }
            .toSet()
        return hits.filterNot { it.place.rank == SearchIndex.BODY_RANK && it.place.id in earlier }
    }

    /** The hit that a grouped search gave for a group, whose [place] has the group's ID */
    private data class GroupHit(val id: String, val place: SearchCursor)

    /**
     * Counts in one search, with no hits. The facets not filtered on are counted once, narrowed by
     * every filter, and each facet that is filtered on is counted on its own, narrowed by the
     * others.
     */
    override suspend fun countFacets(text: String, filters: Map<String, Set<String>>, limit: Int): Map<String, List<FacetCount>> {
        if (limit < 1) {
            throw IllegalArgumentException("A facet must have room for at least one value, not $limit")
        }
        ensureCreated()
        val narrowing = filters.filterValues { it.isNotEmpty() }
        val facets = narrowing.keys.toList()
        val aggregations = json.createObjectNode()
            .set<ObjectNode>(UNFILTERED, filterAggregation(narrowing, every(limit)))
        facets.forEachIndexed { index, facet ->
            aggregations.set<ObjectNode>("$FILTERED$index", filterAggregation(narrowing - facet, valuesOf(facet, limit)))
        }
        val search = json.createObjectNode()
            .put("size", 0)
            .set<ObjectNode>("query", queryOf(text))
            .set<ObjectNode>("aggs", aggregations)
        val answer = send("POST", "/_search", json.writeValueAsString(search)).path("aggregations")
        val unfiltered = answer.path(UNFILTERED).path(NESTED).path("fields").path("buckets")
            .associate { bucket -> bucket.path("key").asText() to countsOf(bucket.path("values")) }
            .filterKeys { it !in narrowing }
        val filtered = facets.mapIndexed { index, facet ->
            facet to countsOf(answer.path("$FILTERED$index").path(NESTED).path("field").path("values"))
        }
        return (unfiltered + filtered).filterValues { it.isNotEmpty() }
    }

    /** Reads the mark from the mapping's `_meta`, which no query reads, so the mark is never found as a document */
    override suspend fun isBuilt(): Boolean {
        ensureCreated()
        return send("GET", "/_mapping", body = null).elements().asSequence()
            .any { index -> index.path("mappings").path("_meta").path(BUILT).asBoolean(false) }
    }

    /** Writes the mark to the mapping's `_meta` */
    override suspend fun markBuilt() {
        ensureCreated()
        val meta = json.createObjectNode().set<ObjectNode>("_meta", json.createObjectNode().put(BUILT, true))
        val _ = send("PUT", "/_mapping", json.writeValueAsString(meta))
    }

    /** Asks OpenSearch to refresh the index now */
    override suspend fun refresh() {
        ensureCreated()
        val _ = send("POST", "/_refresh", body = null)
    }

    /** Closes the HTTP client */
    override fun close() = client.close()

    /**
     * Matches every document for blank [text], at [SearchIndex.TEXT_RANK]. Otherwise each way of
     * matching that [SearchIndex.find] describes scores its rank, and a document takes the best.
     */
    private fun queryOf(text: String): ObjectNode {
        val query = text.trim()
        if (query.isEmpty()) {
            return scored(json.createObjectNode().set("match_all", json.createObjectNode()), SearchIndex.TEXT_RANK)
        }
        val words = wordsOf(text)
        val ranked = json.createArrayNode().add(scored(byText(query, words), SearchIndex.TEXT_RANK))
        if (words.isNotEmpty()) {
            ranked.add(scored(byBody(words), SearchIndex.BODY_RANK))
        }
        // A dis_max takes the best score, where a bool would add them up
        return json.createObjectNode().set("dis_max", json.createObjectNode().set("queries", ranked))
    }

    /** What [queryOf] matches after [place] in the order of [sort], among the groups, or all of it if it's null */
    private fun queryOf(text: String, sort: String, place: SearchCursor?): ObjectNode {
        if (place == null) {
            return queryOf(text)
        }
        val query = text.trim()
        val words = wordsOf(text)
        val byText =
            if (query.isEmpty()) json.createObjectNode().set("match_all", json.createObjectNode())
            else byText(query, words)
        val isAfter = isAfter(sort, place)
        val ranked = json.createArrayNode()
        if (place.rank == SearchIndex.TEXT_RANK) {
            ranked.add(scored(allOf(json.createArrayNode().add(byText).add(isAfter)), SearchIndex.TEXT_RANK))
        }
        if (words.isNotEmpty()) {
            val byBodyAlone = json.createObjectNode().set<ObjectNode>(
                "bool",
                json.createObjectNode()
                    .set<ObjectNode>("must", json.createArrayNode().add(byBody(words)).apply {
                        // Those found by their bodies start again at the top of the order
                        if (place.rank == SearchIndex.BODY_RANK) add(isAfter)
                    })
                    .set("must_not", byText)
            )
            ranked.add(scored(byBodyAlone, SearchIndex.BODY_RANK))
        }
        // A place that only a made-up cursor could give can leave nothing to match
        return if (ranked.isEmpty) {
            json.createObjectNode().set("match_none", json.createObjectNode())
        }
        else {
            json.createObjectNode().set("dis_max", json.createObjectNode().set("queries", ranked))
        }
    }

    /** Whether a document's key for [sort], then its group, come after [place]'s */
    private fun isAfter(sort: String, place: SearchCursor): ObjectNode =
        anyOf(
            json.createArrayNode()
                .add(greaterThan("sorts.$sort", place.sortKey))
                .add(allOf(json.createArrayNode().add(term("sorts.$sort", place.sortKey)).add(greaterThan("group", place.id))))
        )

    /**
     * Whether [query] starts a keyword, or each of [words] matches the text. A query with no words
     * matches by keyword alone, since a bool query with no clauses would match everything.
     */
    private fun byText(query: String, words: List<String>): ObjectNode {
        val should = json.createArrayNode().add(prefix("keywords", query))
        if (words.isNotEmpty()) {
            should.add(allOf(arrayOf(words.map(::inText))))
        }
        return anyOf(should)
    }

    /** Whether [word] matches the start or the stem of a word of the text, in any language */
    private fun inText(word: String): ObjectNode =
        anyOf(arrayOf(TEXT_FIELDS.map { field -> match(field, word, ifStopWord = NONE) }))

    /**
     * Whether each of [words] matches the text or the body, or is a stop word in a body's
     * language, and one of them matches the body, which leaves out a query of only stop words
     */
    private fun byBody(words: List<String>): ObjectNode {
        val each = words.map { word ->
            anyOf(arrayOf(listOf(inText(word)) + BODY_FIELDS.map { field -> match(field, word, ifStopWord = ALL) }))
        }
        val one = anyOf(arrayOf(words.flatMap { word -> BODY_FIELDS.map { field -> match(field, word, ifStopWord = NONE) } }))
        return allOf(arrayOf(each.plusElement(one)))
    }

    /**
     * Whether every word that [field]'s analyzer makes of [word] is in the field. [ifStopWord] says
     * what it matches if the analyzer leaves no words, as it does with a stop word.
     */
    private fun match(field: String, word: String, ifStopWord: String): ObjectNode =
        json.createObjectNode().set(
            "match",
            json.createObjectNode().set(
                field,
                json.createObjectNode().put("query", word).put("operator", "and").put("zero_terms_query", ifStopWord)
            )
        )

    /**
     * The words of [text], where it has spaces, leaving out any with no letter or digit, which an
     * analyzer makes nothing of, so they'd match either nothing or everything
     */
    private fun wordsOf(text: String): List<String> =
        text.trim().split(SPACES).filter { word -> word.any(Char::isLetterOrDigit) }

    private fun arrayOf(nodes: List<JsonNode>): ArrayNode = json.createArrayNode().addAll(nodes)

    private fun allOf(must: JsonNode): ObjectNode =
        json.createObjectNode().set("bool", json.createObjectNode().set("must", must))

    private fun anyOf(should: JsonNode): ObjectNode =
        json.createObjectNode().set(
            "bool",
            json.createObjectNode().put("minimum_should_match", 1).set("should", should)
        )

    /** [query] scoring [rank] for every document it matches */
    private fun scored(query: ObjectNode, rank: Int): ObjectNode =
        json.createObjectNode().set(
            "constant_score",
            json.createObjectNode().put("boost", rank).set("filter", query)
        )

    /** [query] narrowed to the documents that have one of the values of each facet in [filters] */
    private fun filtered(query: ObjectNode, filters: Map<String, Set<String>>): ObjectNode {
        val narrowing = filters.filterValues { it.isNotEmpty() }
        if (narrowing.isEmpty()) {
            return query
        }
        return json.createObjectNode().set(
            "bool",
            json.createObjectNode()
                .set<ObjectNode>("must", query)
                .set("filter", filtersOf(narrowing))
        )
    }

    /** One clause for each facet, which a document matches with any of the facet's values */
    private fun filtersOf(filters: Map<String, Set<String>>) =
        json.createArrayNode().apply {
            filters.forEach { (facet, values) ->
                val match = json.createObjectNode().set<JsonNode>(
                    "bool",
                    json.createObjectNode().set(
                        "filter",
                        json.createArrayNode()
                            .add(json.createObjectNode().set<JsonNode>("term", json.createObjectNode().put("facets.field", facet)))
                            .add(json.createObjectNode().set<JsonNode>("terms", json.createObjectNode().set("facets.value", json.valueToTree(values))))
                    )
                )
                add(json.createObjectNode().set<JsonNode>("nested", json.createObjectNode().put("path", "facets").set("query", match)))
            }
        }

    /** [inner], counted over the documents that match [filters] */
    private fun filterAggregation(filters: Map<String, Set<String>>, inner: ObjectNode): ObjectNode =
        json.createObjectNode()
            .set<ObjectNode>("filter", json.createObjectNode().set("bool", json.createObjectNode().set("filter", filtersOf(filters))))
            .set("aggs", json.createObjectNode().set(NESTED, inner))

    /** Each facet, with up to [limit] of its values */
    private fun every(limit: Int): ObjectNode =
        nested(
            "fields",
            json.createObjectNode()
                .set<ObjectNode>("terms", json.createObjectNode().put("field", "facets.field").put("size", MAX_FACETS))
                .set("aggs", json.createObjectNode().set("values", values(limit)))
        )

    /** Up to [limit] values of [facet] */
    private fun valuesOf(facet: String, limit: Int): ObjectNode =
        nested(
            "field",
            json.createObjectNode()
                .set<ObjectNode>("filter", json.createObjectNode().set("term", json.createObjectNode().put("facets.field", facet)))
                .set("aggs", json.createObjectNode().set("values", values(limit)))
        )

    private fun nested(name: String, inner: ObjectNode): ObjectNode =
        json.createObjectNode()
            .set<ObjectNode>("nested", json.createObjectNode().put("path", "facets"))
            .set("aggs", json.createObjectNode().set(name, inner))

    // Each value's groups are counted from its documents, outside the facets nested in them. OpenSearch
    // counts distinct values closely rather than exactly once there are thousands. A keyword's key
    // order is by its bytes.
    private fun values(limit: Int): ObjectNode =
        json.createObjectNode().set<ObjectNode>(
            "terms",
            json.createObjectNode()
                .put("field", "facets.value")
                .put("size", limit)
                .set(
                    "order",
                    json.createArrayNode()
                        .add(json.createObjectNode().put("$DOCUMENTS>$GROUPS", "desc"))
                        .add(json.createObjectNode().put("_key", "asc"))
                )
        ).set(
            "aggs",
            json.createObjectNode().set(
                DOCUMENTS,
                json.createObjectNode()
                    .set<ObjectNode>("reverse_nested", json.createObjectNode())
                    .set(
                        "aggs",
                        json.createObjectNode().set(
                            GROUPS,
                            json.createObjectNode().set("cardinality", json.createObjectNode().put("field", "group"))
                        )
                    )
            )
        )

    private fun countsOf(values: JsonNode): List<FacetCount> =
        values.path("buckets").map { bucket -> FacetCount(bucket.path("key").asText(), bucket.path(DOCUMENTS).path(GROUPS).path("value").asInt()) }

    private fun prefix(field: String, value: String): ObjectNode =
        json.createObjectNode().set("prefix", json.createObjectNode().put(field, value))

    private fun term(field: String, value: String): ObjectNode =
        json.createObjectNode().set("term", json.createObjectNode().put(field, value))

    private fun greaterThan(field: String, value: String): ObjectNode =
        json.createObjectNode().set("range", json.createObjectNode().set(field, json.createObjectNode().put("gt", value)))

    private fun ascending(field: String): ObjectNode = json.createObjectNode().put(field, "asc")

    /** What OpenSearch keeps of [document]: only what's searched and sorted by */
    private fun sourceOf(document: SearchDocument): ObjectNode =
        json.createObjectNode()
            .put("id", document.id)
            .put("group", document.group)
            .set<ObjectNode>("keywords", json.valueToTree(document.keywords))
            .set<ObjectNode>("text", json.valueToTree(byLanguage(document.text)))
            .set<ObjectNode>("body", json.valueToTree(byLanguage(document.body)))
            .set<ObjectNode>("sorts", json.valueToTree(document.sortKeys))
            .set(
                "facets",
                json.valueToTree(
                    document.facets.flatMap { (facet, values) -> values.map { value -> mapOf("field" to facet, "value" to value) } }
                )
            )

    /** [texts] in the field for each one's language, the languages the index doesn't know together */
    private fun byLanguage(texts: Map<Locale, List<String>>): Map<String, List<String>> =
        texts.entries.groupBy(
            keySelector = { (locale, _) -> locale.language.takeIf { it in LANGUAGES } ?: OTHER },
            valueTransform = { (_, text) -> text }
        ).mapValues { (_, texts) -> texts.flatten() }

    /** Makes the index if it doesn't exist yet, and adds any order its mapping doesn't have */
    private suspend fun ensureCreated() {
        creating.withLock {
            if (!created) {
                create()
                created = true
            }
        }
    }

    /** Makes the index, or adds any order its mapping doesn't have if it's there already */
    private suspend fun create() {
        val keyword = json.createObjectNode().put("type", "keyword")
        val sortFields = json.createObjectNode().apply { sorts.forEach { sort -> set<JsonNode>(sort, keyword) } }
        val properties = json.createObjectNode()
            .set<ObjectNode>("id", keyword)
            .set<ObjectNode>("group", keyword)
            .set<ObjectNode>("keywords", json.createObjectNode().put("type", "keyword").put("normalizer", FOLDED))
            .set<ObjectNode>("text", textFields())
            .set<ObjectNode>("body", bodyFields())
            .set<ObjectNode>("sorts", json.createObjectNode().set("properties", sortFields))
            .set<ObjectNode>(
                "facets",
                json.createObjectNode()
                    .put("type", "nested")
                    .set("properties", json.createObjectNode().set<ObjectNode>("field", keyword).set("value", keyword))
            )
        val index = json.createObjectNode()
            // One copy is enough, since the index can be built again from the topic
            .set<ObjectNode>(
                "settings",
                json.createObjectNode().put("number_of_shards", 1).put("number_of_replicas", 0).set("analysis", analysis())
            )
            .set<ObjectNode>("mappings", json.createObjectNode().put("dynamic", "strict").set("properties", properties))
        val response = request("PUT", "", json.writeValueAsString(index))
        if (response.statusCode() !in 200..299 && errorType(response) != ALREADY_EXISTS) {
            throw IllegalStateException("OpenSearch couldn't make $base: ${response.body()}")
        }
        val _ = send("PUT", "/_mapping", json.writeValueAsString(json.createObjectNode().set<ObjectNode>("properties", properties)))
    }

    /**
     * The text's field for each language. Each keeps the start of every word, which a word typed
     * is compared with whole, and the stem of every word, if the language has a stemmer.
     */
    private fun textFields(): ObjectNode =
        json.createObjectNode().set(
            "properties",
            json.createObjectNode().apply {
                LANGUAGES.forEach { (language, analysis) ->
                    set<ObjectNode>(language, field(PREFIXES, WORDS, stems = analysis.stemmer?.let { "$language-$STEMS" }))
                }
            }
        )

    /**
     * The body's field for each language, as the text's, but without its stop words, and keeping
     * only starts at least [SearchIndex.MIN_BODY_PREFIX] letters long
     */
    private fun bodyFields(): ObjectNode =
        json.createObjectNode().set(
            "properties",
            json.createObjectNode().apply {
                LANGUAGES.forEach { (language, analysis) ->
                    set<ObjectNode>(
                        language,
                        field(
                            analyzer = "$language-$BODY_PREFIXES",
                            searchAnalyzer = "$language-$BODY_WORDS",
                            stems = analysis.stemmer?.let { "$language-$BODY_STEMS" }
                        )
                    )
                }
            }
        )

    /** A text field written with [analyzer] and searched with [searchAnalyzer], with a field of [stems] if there's one */
    private fun field(analyzer: String, searchAnalyzer: String, stems: String?): ObjectNode =
        json.createObjectNode()
            .put("type", "text")
            .put("analyzer", analyzer)
            .put("search_analyzer", searchAnalyzer)
            .apply {
                stems?.let {
                    set<ObjectNode>("fields", json.createObjectNode().set(STEMS, json.createObjectNode().put("type", "text").put("analyzer", it)))
                }
            }

    /**
     * How OpenSearch reads text. Every analyzer splits text into words with OpenSearch's standard
     * tokenizer, lowercases them and takes their accents off. A language's stop words are removed
     * and its stems made before the accents go, since its lists are written with them.
     */
    private fun analysis(): ObjectNode {
        val filters = json.createObjectNode()
            .set<ObjectNode>(PREFIXES, prefixes(minimum = 1))
            .set<ObjectNode>(BODY_PREFIXES, prefixes(minimum = SearchIndex.MIN_BODY_PREFIX))
        val analyzers = json.createObjectNode()
            .set<ObjectNode>(WORDS, analyzer(emptyList()))
            .set<ObjectNode>(PREFIXES, analyzer(emptyList(), PREFIXES))
        LANGUAGES.forEach { (language, analysis) ->
            val stop = analysis.stopWords?.let { stopWords ->
                filters.set<ObjectNode>("$language-$STOP", json.createObjectNode().put("type", "stop").put("stopwords", stopWords))
                "$language-$STOP"
            }
            val stem = analysis.stemmer?.let { stemmer ->
                filters.set<ObjectNode>("$language-$STEMS", json.createObjectNode().put("type", "stemmer").put("language", stemmer))
                "$language-$STEMS"
            }
            analyzers.set<ObjectNode>("$language-$BODY_WORDS", analyzer(listOfNotNull(stop)))
            analyzers.set<ObjectNode>("$language-$BODY_PREFIXES", analyzer(listOfNotNull(stop), BODY_PREFIXES))
            stem?.let {
                analyzers.set<ObjectNode>("$language-$STEMS", analyzer(listOf(stem)))
                analyzers.set<ObjectNode>("$language-$BODY_STEMS", analyzer(listOfNotNull(stop, stem)))
            }
        }
        return json.createObjectNode()
            .set<ObjectNode>("filter", filters)
            .set<ObjectNode>("analyzer", analyzers)
            .set(
                "normalizer",
                json.createObjectNode().set<ObjectNode>(FOLDED, json.createObjectNode().put("type", "custom").set("filter", json.valueToTree(listOf(LOWERCASE, ASCII_FOLDING))))
            )
    }

    /** Keeps each word, and its starts from [minimum] letters long, up to [MAX_PREFIX] */
    private fun prefixes(minimum: Int): ObjectNode =
        json.createObjectNode()
            .put("type", "edge_ngram")
            .put("min_gram", minimum)
            .put("max_gram", MAX_PREFIX)
            .put("preserve_original", true)

    /** Lowercases words, applies [language]'s filters, takes their accents off, then applies [after], if any */
    private fun analyzer(language: List<String>, after: String? = null): ObjectNode =
        json.createObjectNode()
            .put("type", "custom")
            .put("tokenizer", "standard")
            .set(
                "filter",
                json.valueToTree(listOf(LOWERCASE) + language + ASCII_FOLDING + listOfNotNull(after))
            )

    /** [path]'s answer as JSON, or an exception saying what OpenSearch said if it refused */
    private suspend fun send(
        method: String,
        path: String,
        body: String?,
        contentType: String = "application/json"
    ): JsonNode {
        val response = request(method, path, body, contentType)
        if (response.statusCode() !in 200..299) {
            throw IllegalStateException("OpenSearch answered $method $base$path with ${response.statusCode()}: ${response.body()}")
        }
        return json.readTree(response.body())
    }

    private suspend fun request(
        method: String,
        path: String,
        body: String?,
        contentType: String = "application/json"
    ): HttpResponse<String> {
        val request = HttpRequest.newBuilder(URI.create(base + path))
            .header("Content-Type", contentType)
            .method(method, body?.let { HttpRequest.BodyPublishers.ofString(it) } ?: HttpRequest.BodyPublishers.noBody())
            .build()
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofString()).await()
    }

    private fun errorType(response: HttpResponse<String>): String? =
        runCatching { json.readTree(response.body()).path("error").path("type").asText() }.getOrNull()

    /**
     * How the index reads a language
     *
     * @property stemmer the OpenSearch stemmer for it, or null to keep words as they are
     * @property stopWords OpenSearch's list of its stop words, or null to keep every word
     */
    private class Analysis(val stemmer: String?, val stopWords: String?)

    private companion object {
        /** The field for every language the index doesn't know */
        const val OTHER = "other"

        // Each language's field is named by its ISO 639 code, as in a Locale
        val LANGUAGES = mapOf(
            "en" to Analysis(stemmer = "english", stopWords = "_english_"),
            "es" to Analysis(stemmer = "light_spanish", stopWords = "_spanish_"),
            OTHER to Analysis(stemmer = null, stopWords = null)
        )

        /** Every field of the text and their stems, which a word matches in any of */
        val TEXT_FIELDS = LANGUAGES.flatMap { (language, analysis) ->
            listOfNotNull("text.$language", analysis.stemmer?.let { "text.$language.$STEMS" })
        }

        /** Every field of the body and their stems */
        val BODY_FIELDS = LANGUAGES.flatMap { (language, analysis) ->
            listOfNotNull("body.$language", analysis.stemmer?.let { "body.$language.$STEMS" })
        }

        // Longer than nearly every word, which still matches once it's typed in full
        const val MAX_PREFIX = 20

        val SPACES = Regex("\\s+")

        // What a match gives when the analyzer leaves no words
        const val NONE = "none"
        const val ALL = "all"

        const val LOWERCASE = "lowercase"
        const val ASCII_FOLDING = "asciifolding"
        const val FOLDED = "folded"
        const val WORDS = "words"
        const val PREFIXES = "prefixes"
        const val STEMS = "stems"
        const val STOP = "stop"
        const val BODY_WORDS = "body-words"
        const val BODY_PREFIXES = "body-prefixes"
        const val BODY_STEMS = "body-stems"

        /** What OpenSearch says when a document's version is older than the one it has */
        const val VERSION_CONFLICT = "version_conflict_engine_exception"

        const val ALREADY_EXISTS = "resource_already_exists_exception"

        // The mark that the index has been built from everything. An index built before documents had
        // groups has another, so it's built again.
        const val BUILT = "built-with-groups"

        // A cap on how many facets are counted, far more than a shop has attributes
        const val MAX_FACETS = 1000

        const val UNFILTERED = "unfiltered"
        const val FILTERED = "filtered-"
        const val NESTED = "nested"
        const val DOCUMENTS = "documents"
        const val GROUPS = "groups"
    }
}
