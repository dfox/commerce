package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import io.dfox.commerce.service.sales.cart.CartServiceError.CartExpiryFailed
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Instant

class JsonMessagesTest {

    @Test
    fun `a record that can't be read is written with why in place of its event`() {
        val position = mockk<LogPosition>()
        every { position.toString() } returns "p0@3"
        val record = LogRecord<Any>(log = "carts", position, key = "cart-1", Err(EventDecodeFailed("Unknown event")), correlationId = null)
        val failed = DeadLetterRecordFailed(Instant.parse("2026-01-01T12:00:00Z"), "test", record, IllegalStateException("Down"))

        val written = JsonMessages.envelope(failed, key = "test")["payload"]["record"]

        assertEquals("Unknown event", written["unreadable"].asText())
        assertEquals(null, written["event"])
    }

    @Test
    fun `a record is written with its message in its envelope, an operation from the JSON it was reported as`() {
        val position = PartitionOffset(0, 1)
        val failed = CartExpiryFailed(Instant.parse("2026-01-01T12:00:00Z"), IllegalStateException("Down"))
        val operation = LogRecord<Any>(log = "operations", position, key = "cart", event = Ok(JsonMessages.operation(failed, source = "cart")), correlationId = null)
        val unreadable = LogRecord<Any>(log = "carts", position, key = "cart-1", Err(EventDecodeFailed("Unknown event")), correlationId = null)

        val written = JsonMessages.recordJson(operation)
        val json = JsonMessages.mapper.readTree(written.json)

        assertEquals("CartExpiryFailed" to "ERROR", written.type to written.level)
        assertEquals("cart", json["key"].asText())
        assertTrue(json["stackTrace"].asText().contains("Down"))
        assertEquals("EventDecodeFailed" to "WARN", JsonMessages.recordJson(unreadable).let { it.type to it.level })
    }
}
