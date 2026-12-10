package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.service.Actor
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.Uuid

class RecordServiceTest {

    private val records = mockk<Records>()
    private val service = RecordService(records)
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    // A cart's item, added by the shopper's request
    private val record = RecordView(
        id = "carts/0000000000@0000000000000000007",
        log = "carts",
        key = "cart-1",
        type = "CartItemAdded",
        level = "INFO",
        writtenAt = at,
        correlationId = Uuid.random(),
        actor = Actor.Shopper(ShopperId.random()),
        via = null,
        details = "{}"
    )

    @Test
    fun `finds a correlation ID's records from the oldest, a page at a time`() = runBlocking {
        val correlationId = Uuid.random()
        val page = Page(listOf(record), RecordCursor(at, "carts/0@1"))
        coEvery { records.findByCorrelationId(correlationId, after = null, size = Page.SIZE) } returns page

        assertEquals(page, service.findByCorrelationId(correlationId))
    }

    @Test
    fun `finds an actor's records from where a page left off`() = runBlocking {
        val actor = Actor.Process("cart-expiry")
        val after = RecordCursor(at, "carts/0@1")
        val page = Page<RecordView, RecordCursor>(emptyList(), next = null)
        coEvery { records.findByActor(actor, after, size = 5) } returns page

        assertEquals(page, service.findByActor(actor, after, size = 5))
    }
}
