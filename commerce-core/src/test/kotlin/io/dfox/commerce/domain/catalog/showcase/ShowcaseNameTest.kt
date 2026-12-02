package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.MaxLengthExceeded
import io.dfox.commerce.validation.PatternMismatch
import kotlin.test.Test
import kotlin.test.assertEquals

class ShowcaseNameTest {

    @Test
    fun `holds a name of words joined by hyphens`() {
        val longest = "x".repeat(ShowcaseName.MAX_LENGTH)

        assertEquals("home", ShowcaseName.of("home").unwrap().value)
        assertEquals("summer-2026", ShowcaseName.of("summer-2026").unwrap().toString())
        assertEquals(longest, ShowcaseName.of(longest).unwrap().value)
    }

    @Test
    fun `home is the same as the name it holds`() {
        assertEquals(ShowcaseName.of("home").unwrap(), ShowcaseName.HOME)
    }

    @Test
    fun `rejects a too long name`() {
        val tooLong = "x".repeat(ShowcaseName.MAX_LENGTH + 1)

        assertEquals(MaxLengthExceeded(ShowcaseName.MAX_LENGTH, tooLong.length), ShowcaseName.of(tooLong).getError())
    }

    @Test
    fun `rejects a name that would need escaping in a URL or could be written two ways`() {
        listOf("", "Home", "two words", "-home", "home-", "home--page", "home/page").forEach { value ->
            assertEquals(PatternMismatch("[a-z0-9]+(-[a-z0-9]+)*", value), ShowcaseName.of(value).getError(), value)
        }
    }
}
