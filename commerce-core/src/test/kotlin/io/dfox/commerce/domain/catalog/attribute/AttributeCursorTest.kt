package io.dfox.commerce.domain.catalog.attribute

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class AttributeCursorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @Test
    fun `the oldest attribute comes first, then the lowest id`() {
        val (low, high) = listOf(AttributeId.random(), AttributeId.random()).sortedBy { it.value }
        val later = AttributeCursor(at + 1.minutes, low)
        val soonHigh = AttributeCursor(at, high)
        val soonLow = AttributeCursor(at, low)

        assertEquals(listOf(soonLow, soonHigh, later), listOf(later, soonHigh, soonLow).sorted())
    }
}
