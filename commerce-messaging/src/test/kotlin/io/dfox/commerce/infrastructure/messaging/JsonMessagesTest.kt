package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import io.mockk.every
import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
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
}
