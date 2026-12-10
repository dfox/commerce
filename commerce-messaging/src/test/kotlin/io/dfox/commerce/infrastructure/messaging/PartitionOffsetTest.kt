package io.dfox.commerce.infrastructure.messaging

import io.mockk.mockk
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class PartitionOffsetTest {

    @Test
    fun `a position is read back from what it wrote`() {
        val position = PartitionOffset(7, 42)

        assertEquals(position, PartitionOffset.parse(position.encoded()))
    }

    @Test
    fun `a position's ordered text sorts as its partition and offset do as numbers`() {
        val positions = listOf(PartitionOffset(2, 9), PartitionOffset(2, 10), PartitionOffset(2, Long.MAX_VALUE), PartitionOffset(10, 0))

        assertEquals(positions.map { it.ordered() }, positions.map { it.ordered() }.sorted())
    }

    @Test
    fun `text that isn't a partition and an offset is a bug`() {
        val error = assertFailsWith<IllegalArgumentException> { PartitionOffset.parse("p7@42") }

        assertEquals("Not a partition and offset: p7@42", error.message)
    }

    @Test
    fun `a position reaches only one at or before it in the same partition`() {
        val position = PartitionOffset(7, 42)

        assertTrue(position.reaches(PartitionOffset(7, 42)))
        assertFalse(position.reaches(PartitionOffset(7, 43)))
        assertFalse(position.reaches(PartitionOffset(6, 1)))
        assertFalse(position.reaches(mockk<LogPosition>()))
    }
}
