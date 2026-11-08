package io.dfox.commerce.validation

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals

class CollectTest {

    @Test
    fun testPassesEveryValueInOrder() {
        assertEquals(listOf("a", "b"), collect(listOf(Ok("a"), Ok("b"))) { it }.unwrap())
    }

    @Test
    fun testPassesNothingForNoResults() {
        assertEquals(emptyList(), collect(emptyList<Result<String, ValidationError>>()) { it }.unwrap())
    }

    @Test
    fun testPassesANullValue() {
        assertEquals(listOf(null, "b"), collect(listOf<Result<String?, ValidationError>>(Ok(null), Ok("b"))) { it }.unwrap())
    }

    @Test
    fun testReportsEveryErrorInOrderWithoutCollecting() {
        var collected = false

        val result = collect(listOf(Err(Required), Ok("b"), Err(MaxLengthExceeded(1, 2)))) { collected = true }

        assertEquals(listOf(Required, MaxLengthExceeded(1, 2)), result.getError())
        assertEquals(false, collected)
    }

    @Test
    fun testReportsEachOfSeveralErrorsFromOneCheckOnItsOwn() {
        val several = ValidationErrors(listOf(FieldInvalid("a", Required), FieldInvalid("b", Required)))

        assertEquals(
            listOf(MissingKey("x"), FieldInvalid("a", Required), FieldInvalid("b", Required)),
            collect(listOf<Result<String, ValidationError>>(Err(MissingKey("x")), Err(several))) { it }.getError()
        )
    }

    @Test
    fun testOverloadsPassEachValueToItsParameter() {
        assertEquals("a1", collect(Ok("a"), Ok(1)) { a, b -> "$a$b" }.unwrap())
        assertEquals(listOf(Required), collect(Ok("a"), Err(Required), Ok(true)) { _, _, _ -> Unit }.getError())
    }
}
