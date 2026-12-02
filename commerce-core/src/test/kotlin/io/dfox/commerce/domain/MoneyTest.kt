package io.dfox.commerce.domain

import com.github.michaelbull.result.unwrap
import com.github.michaelbull.result.getError
import io.dfox.commerce.validation.MaxDecimalPlacesExceeded
import io.dfox.commerce.validation.MaxWholeDigitsExceeded
import io.dfox.commerce.validation.Negative
import java.math.BigDecimal
import java.util.Currency
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

class MoneyTest {

    private fun dollars(amount: String) = Money.usd(BigDecimal(amount)).unwrap()

    @Test
    fun `adds amounts`() {
        assertEquals(Money.usd(350).unwrap(), Money.usd(100).unwrap() + Money.usd(250).unwrap())
    }

    @Test
    fun `multiplies by a quantity`() {
        assertEquals(Money.usd(1999 * 3).unwrap(), Money.usd(1999).unwrap() * 3)
    }

    @Test
    fun `zero has the currency's decimal places`() {
        assertEquals(Money.usd(0).unwrap(), Money.zero(Money.USD))
        assertEquals("0", Money.zero(Currency.getInstance("JPY")).amount.toPlainString())
    }

    @Test
    fun `zero is allowed`() {
        assertEquals(Money.usd(0).unwrap(), Money.usd(0).unwrap() * 5)
    }

    @Test
    fun `cents and dollars mean the same`() {
        assertEquals(dollars("19.99"), Money.usd(1999).unwrap())
        assertEquals("19.99", Money.usd(1999).unwrap().amount.toPlainString())
    }

    @Test
    fun `equal amounts are equal whatever they were written as`() {
        assertEquals(dollars("19.9"), dollars("19.90"))
        assertEquals(dollars("20"), dollars("2E+1"))
        assertEquals(dollars("19.9").hashCode(), dollars("19.90").hashCode())
    }

    @Test
    fun `rejects a negative amount`() {
        assertEquals(Negative(BigDecimal("-0.01")), Money.usd(-1).getError())
        assertEquals(Negative(BigDecimal("-0.01")), Money.of(BigDecimal("-0.01"), Money.USD).getError())
    }

    @Test
    fun `rejects a fraction of a cent`() {
        assertEquals(MaxDecimalPlacesExceeded(2, 3), Money.usd(BigDecimal("19.999")).getError())
        assertEquals(dollars("19.99"), Money.usd(BigDecimal("19.990")).unwrap())
    }

    @Test
    fun `uses the currency's own decimal places`() {
        val yen = Currency.getInstance("JPY")

        assertEquals("1500", Money.of(BigDecimal("1500"), yen).unwrap().amount.toPlainString())
        assertEquals(MaxDecimalPlacesExceeded(0, 1), Money.of(BigDecimal("1500.5"), yen).getError())
    }

    @Test
    fun `rejects a digit count that would be costly to make exact`() {
        val _ = Money.usd(BigDecimal("9".repeat(30))).unwrap()
        assertEquals(MaxWholeDigitsExceeded(30, 31), Money.usd(BigDecimal("9".repeat(31))).getError())
        assertEquals(MaxWholeDigitsExceeded(30, 1_000_000_001), Money.usd(BigDecimal("1E+1000000000")).getError())
    }

    @Test
    fun `reports only the first problem`() {
        assertEquals(Negative(BigDecimal("-1.001")), Money.usd(BigDecimal("-1.001")).getError())
    }

    @Test
    fun `rejects adding a different currency`() {
        val euros = Money.of(BigDecimal("1.00"), Currency.getInstance("EUR")).unwrap()

        assertFailsWith<IllegalArgumentException> { Money.usd(100).unwrap() + euros }
    }

    @Test
    fun `rejects taking away a different currency or more than there is`() {
        val euros = Money.of(BigDecimal("1.00"), Currency.getInstance("EUR")).unwrap()

        assertFailsWith<IllegalArgumentException> { Money.usd(100).unwrap() - euros }
        assertFailsWith<IllegalArgumentException> { dollars("1.00") - dollars("1.01") }
    }

    @Test
    fun `amounts beyond a long do not overflow`() {
        val price = dollars("92233720368547758.07")

        val total = price * Int.MAX_VALUE + price

        assertEquals(BigDecimal("198070406285660843962385039.36"), total.amount)
    }
}
