package io.dfox.commerce.domain.operations.deadletter

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class DeadLetterCursorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `the oldest dead letter comes first, then the lowest id`() {
        val (low, high) = listOf(DeadLetterId.random(), DeadLetterId.random()).sortedBy { it.value }
        val later = DeadLetterCursor(at + 1.minutes, low)
        val soonHigh = DeadLetterCursor(at, high)
        val soonLow = DeadLetterCursor(at, low)

        assertEquals(listOf(soonLow, soonHigh, later), listOf(later, soonHigh, soonLow).sorted())
    }
}
