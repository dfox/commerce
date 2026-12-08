package io.dfox.commerce.infrastructure.search

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * What every [RecordIndex] must do, which each index's own test checks against its real server
 */
abstract class RecordIndexContract {

    /** A new, empty index */
    protected abstract fun index(): RecordIndex

    private val index by lazy { index() }

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    /** A record with [id], written [seconds] after [at], for [correlationId] and [actor] */
    private fun record(
        id: String,
        seconds: Int = 0,
        correlationId: String? = REQUEST,
        actor: String? = SHOPPER,
        via: String? = null
    ) =
        RecordDocument(
            id = id,
            log = "carts",
            key = "cart-1",
            type = "CartItemAdded",
            level = "INFO",
            writtenAt = at + seconds.seconds,
            correlationId = correlationId,
            actor = actor,
            via = via,
            details = """{"type":"CartItemAdded","payload":{"quantity":$seconds}}"""
        )

    private suspend fun put(vararg records: RecordDocument) {
        index.putAll(records.toList())
        index.refresh()
    }

    private suspend fun idsFor(correlationId: String, after: RecordPlace? = null, limit: Int = 10): List<String> =
        index.findByCorrelationId(correlationId, after, limit).records.map { it.id }

    private suspend fun idsOf(actor: String, after: RecordPlace? = null, limit: Int = 10): List<String> =
        index.findByActor(actor, after, limit).records.map { it.id }

    @Test
    fun `finds the records written for a correlation ID oldest first and no others`() = runBlocking {
        put(record("b", seconds = 2), record("a", seconds = 1), record("other", correlationId = OTHER_REQUEST))

        assertEquals(listOf("a", "b"), idsFor(REQUEST))
    }

    @Test
    fun `finds the records written for an actor newest first and no others`() = runBlocking {
        put(
            record("a", seconds = 1),
            record("b", seconds = 2, correlationId = OTHER_REQUEST),
            record("other", actor = "shopper:another")
        )

        assertEquals(listOf("b", "a"), idsOf(SHOPPER))
    }

    @Test
    fun `records written at the same time are ordered by their IDs`() = runBlocking {
        put(record("b"), record("a"), record("c"))

        assertEquals(listOf("a", "b", "c"), idsFor(REQUEST))
        assertEquals(listOf("c", "b", "a"), idsOf(SHOPPER))
    }

    @Test
    fun `a page starts after the last one's place, and the last page says there are no more`() = runBlocking {
        put(record("a", seconds = 1), record("b", seconds = 2), record("c", seconds = 3))

        val first = index.findByCorrelationId(REQUEST, after = null, limit = 2)
        val second = index.findByCorrelationId(REQUEST, first.next, limit = 2)
        val newest = index.findByActor(SHOPPER, after = null, limit = 2)
        val oldest = index.findByActor(SHOPPER, newest.next, limit = 2)

        assertEquals(listOf("a", "b"), first.records.map { it.id })
        assertEquals(RecordPlace(at + 2.seconds, "b"), first.next)
        assertEquals(listOf("c"), second.records.map { it.id })
        assertNull(second.next)
        assertEquals(listOf("c", "b"), newest.records.map { it.id })
        assertEquals(listOf("a"), oldest.records.map { it.id })
        assertNull(oldest.next)
    }

    @Test
    fun `a page that holds exactly what's left says there are no more`() = runBlocking {
        put(record("a", seconds = 1), record("b", seconds = 2))

        assertNull(index.findByCorrelationId(REQUEST, after = null, limit = 2).next)
    }

    @Test
    fun `a record is kept as it was written, and writing it again changes nothing`() = runBlocking {
        val written = record("a", seconds = 1, via = "inventory-from-sales")
        put(written)
        put(written)

        assertEquals(listOf(written), index.findByCorrelationId(REQUEST, after = null, limit = 10).records)
    }

    @Test
    fun `a record that names no correlation ID or actor is found by neither`() = runBlocking {
        put(record("a", correlationId = null, actor = null))

        assertEquals(emptyList(), idsFor(REQUEST))
        assertEquals(emptyList(), idsOf(SHOPPER))
    }

    @Test
    fun `an ID or actor with no records has an empty last page`() = runBlocking {
        val page = index.findByActor("shopper:nobody", after = null, limit = 10)

        assertEquals(RecordPage(emptyList(), next = null), page)
        assertEquals(emptyList(), idsFor("no-such-request"))
    }

    @Test
    fun `a page that can't hold a record is a bug`() = runBlocking {
        val _ = assertFailsWith<IllegalArgumentException> { index.findByCorrelationId(REQUEST, after = null, limit = 0) }
        val _ = assertFailsWith<IllegalArgumentException> { index.findByActor(SHOPPER, after = null, limit = 0) }
    }

    @Test
    fun `an index is built once it's marked`() = runBlocking {
        assertFalse(index.isBuilt())

        index.markBuilt()

        assertTrue(index.isBuilt())
    }

    private companion object {
        const val REQUEST = "5f0c6a52-6b3f-4c1e-9a4d-2f1f8d6d0a11"
        const val OTHER_REQUEST = "9a1e2b3c-4d5e-4f60-8a7b-0c1d2e3f4a5b"
        const val SHOPPER = "shopper:7d2c4e10-1b2a-4c3d-8e9f-a0b1c2d3e4f5"
    }
}
