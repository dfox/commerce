package io.dfox.commerce.domain

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class PageTest {

    @Test
    fun `a page that has more after it starts the next after its last item`() {
        assertEquals(Page(listOf(1, 2), next = "2"), Page.of(sequenceOf(1, 2, 3), size = 2) { it.toString() })
    }

    @Test
    fun `the last page has no next`() {
        assertEquals(Page<Int, String>(listOf(1, 2), next = null), Page.of(sequenceOf(1, 2), size = 2) { it.toString() })
    }

    @Test
    fun `a page that holds nothing is a bug`() {
        assertFailsWith<IllegalArgumentException> { Page.of(sequenceOf(1), size = 0) { it.toString() } }
    }
}
