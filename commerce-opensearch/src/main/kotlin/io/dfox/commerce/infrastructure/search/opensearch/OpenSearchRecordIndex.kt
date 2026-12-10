package io.dfox.commerce.infrastructure.search.opensearch

import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.dfox.commerce.infrastructure.search.RecordDocument
import io.dfox.commerce.infrastructure.search.RecordIndex
import io.dfox.commerce.infrastructure.search.RecordPage
import io.dfox.commerce.infrastructure.search.RecordPlace
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Instant

/**
 * The index of records on OpenSearch. Every field but the record's details is a keyword, compared
 * whole, and its time is kept to the millisecond, as Kafka keeps it. The details are kept but never
 * searched. A page is sorted by time and then by ID, and the next one starts after the last one's
 * place with a `search_after`.
 *
 * Writes don't wait for the index to refresh, which it does every second, so a find sees them
 * within a second unless [refresh] is called. The index is made whenever it's used and isn't there,
 * as the first time, or after OpenSearch lost it, with a mapping that refuses any field it doesn't
 * list.
 *
 * @param config where OpenSearch is, and the index's name, from [OpenSearchConfig.records]
 */
class OpenSearchRecordIndex(config: OpenSearchConfig) : RecordIndex, AutoCloseable {

    private val json = jacksonObjectMapper()

    private val http = OpenSearchHttp(config.url.trimEnd('/') + "/" + config.records, json)

    private val creating = Mutex()

    /** Whether this has brought the index's mapping up to date, which is only changed under the lock */
    @Volatile
    private var updated = false

    /** Writes the records in one bulk request, each under its ID, so writing one again changes nothing */
    override suspend fun putAll(records: Collection<RecordDocument>) {
        if (records.isEmpty()) {
            return
        }
        ensureCreated()
        // The bulk API takes a line saying what to do, then the document, for each one
        val body = records.joinToString(separator = "\n", postfix = "\n") { record ->
            val action = json.createObjectNode().set<JsonNode>("index", json.createObjectNode().put("_id", record.id))
            json.writeValueAsString(action) + "\n" + json.writeValueAsString(sourceOf(record))
        }
        val response = http.send("POST", "/_bulk", body, contentType = "application/x-ndjson")
        val failed = response.path("items").mapNotNull { item -> item.path("index").path("error").takeUnless { it.isMissingNode } }
        if (failed.isNotEmpty()) {
            throw IllegalStateException("OpenSearch refused records: $failed")
        }
    }

    /** Finds the records whose correlation ID is [correlationId], sorted by time and then by ID */
    override suspend fun findByCorrelationId(correlationId: String, after: RecordPlace?, limit: Int): RecordPage =
        find(field = CORRELATION_ID, value = correlationId, order = ASCENDING, after, limit)

    /** Finds the records whose actor is [actor], sorted by time and then by ID, newest first */
    override suspend fun findByActor(actor: String, after: RecordPlace?, limit: Int): RecordPage =
        find(field = ACTOR, value = actor, order = DESCENDING, after, limit)

    /** Asks OpenSearch to refresh the index now */
    override suspend fun refresh() {
        ensureCreated()
        val _ = http.send("POST", "/_refresh", body = null)
    }

    /** Reads the mark from the mapping's `_meta`, which no query reads */
    override suspend fun isBuilt(): Boolean {
        ensureCreated()
        return http.hasMark(BUILT)
    }

    /** Writes the mark to the mapping's `_meta` */
    override suspend fun markBuilt() {
        ensureCreated()
        http.mark(BUILT)
    }

    /** Closes the HTTP client */
    override fun close() = http.close()

    /**
     * A page of the records whose [field] is [value], in [order] by time and then by ID, after
     * [after]. It asks for one more than [limit], which says whether there's another page.
     */
    private suspend fun find(field: String, value: String, order: String, after: RecordPlace?, limit: Int): RecordPage {
        if (limit < 1) {
            throw IllegalArgumentException("A page must hold at least one record, not $limit")
        }
        ensureCreated()
        val search = json.createObjectNode()
            .put("size", limit + 1)
            .set<ObjectNode>("query", json.createObjectNode().set<ObjectNode>("term", json.createObjectNode().put(field, value)))
            .set<ObjectNode>(
                "sort",
                json.createArrayNode()
                    .add(json.createObjectNode().put(WRITTEN_AT, order))
                    .add(json.createObjectNode().put(ID, order))
            )
        if (after != null) {
            val _ = search.set<ObjectNode>(
                "search_after",
                json.createArrayNode().add(after.writtenAt.toEpochMilliseconds()).add(after.id)
            )
        }
        val found = http.send("POST", "/_search", json.writeValueAsString(search))
            .path("hits").path("hits")
            .map { hit -> recordOf(hit.path("_source")) }
        val page = found.take(limit)
        val next = if (found.size > limit) page.last().let { RecordPlace(it.writtenAt, it.id) } else null
        return RecordPage(page, next)
    }

    /** [record] as the index keeps it */
    private fun sourceOf(record: RecordDocument): ObjectNode =
        json.createObjectNode()
            .put(ID, record.id)
            .put(LOG, record.log)
            .put(KEY, record.key)
            .put(TYPE, record.type)
            .put(LEVEL, record.level)
            .put(WRITTEN_AT, record.writtenAt.toEpochMilliseconds())
            .put(CORRELATION_ID, record.correlationId)
            .put(ACTOR, record.actor)
            .put(VIA, record.via)
            .put(DETAILS, record.details)

    /** The record that [source] keeps */
    private fun recordOf(source: JsonNode): RecordDocument =
        RecordDocument(
            id = source.path(ID).asText(),
            log = source.path(LOG).asText(),
            key = source.path(KEY).asText(),
            type = source.path(TYPE).asText(),
            level = source.path(LEVEL).asText(),
            writtenAt = Instant.fromEpochMilliseconds(source.path(WRITTEN_AT).asLong()),
            correlationId = source.path(CORRELATION_ID).textOrNull(),
            actor = source.path(ACTOR).textOrNull(),
            via = source.path(VIA).textOrNull(),
            details = source.path(DETAILS).asText()
        )

    /** The text, or null where the field is null or missing */
    private fun JsonNode.textOrNull(): String? = takeUnless { it.isNull || it.isMissingNode }?.asText()

    /**
     * Makes the index, or adds any field its mapping doesn't have, the first time it's used, and
     * after that makes it again if it isn't there. It asks each time, rather than remembering, since
     * OpenSearch can lose the index while the server runs, and a write to an index that isn't there
     * makes one with a mapping OpenSearch guesses, where an ID is text that can't be sorted on. Only
     * making it takes the lock, so a node's requests don't wait for each other's check. Every request
     * on a node waits for the first use, so none finds the index while it's being made and searches a
     * shard that isn't ready yet. One that comes while it's made again, after OpenSearch lost it,
     * can, and fails.
     */
    private suspend fun ensureCreated() {
        if (updated && http.exists()) {
            return
        }
        creating.withLock {
            if (!updated || !http.exists()) {
                create()
                updated = true
            }
        }
    }

    /** Makes the index, or adds any field its mapping doesn't have if it's there already */
    private suspend fun create() {
        val keyword = json.createObjectNode().put("type", "keyword")
        val properties = json.createObjectNode()
            .set<ObjectNode>(ID, keyword)
            .set<ObjectNode>(LOG, keyword)
            .set<ObjectNode>(KEY, keyword)
            .set<ObjectNode>(TYPE, keyword)
            .set<ObjectNode>(LEVEL, keyword)
            .set<ObjectNode>(WRITTEN_AT, json.createObjectNode().put("type", "date").put("format", "epoch_millis"))
            .set<ObjectNode>(CORRELATION_ID, keyword)
            .set<ObjectNode>(ACTOR, keyword)
            .set<ObjectNode>(VIA, keyword)
            // Only read back, never searched
            .set<ObjectNode>(DETAILS, json.createObjectNode().put("type", "text").put("index", false))
        // One copy is enough, since the index can be built again from the topics
        http.create(json.createObjectNode().put("number_of_shards", 1).put("number_of_replicas", 0), properties)
    }

    private companion object {
        const val ID = "id"
        const val LOG = "log"
        const val KEY = "key"
        const val TYPE = "type"
        const val LEVEL = "level"
        const val WRITTEN_AT = "writtenAt"
        const val CORRELATION_ID = "correlationId"
        const val ACTOR = "actor"
        const val VIA = "via"
        const val DETAILS = "details"

        const val ASCENDING = "asc"
        const val DESCENDING = "desc"

        // The mark that the index has been built from every topic
        const val BUILT = "built"
    }
}
