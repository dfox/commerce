package io.dfox.commerce.domain

import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.inventory.ReservationId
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
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine

class MoneyTest {

    private fun dollars(amount: String) = Money.usd(BigDecimal(amount)).unwrap()

    @Test
    fun testAddsAmounts() {
        assertEquals(Money.usd(350).unwrap(), Money.usd(100).unwrap() + Money.usd(250).unwrap())
    }

    @Test
    fun testMultipliesByAQuantity() {
        assertEquals(Money.usd(1999 * 3).unwrap(), Money.usd(1999).unwrap() * 3)
    }

    @Test
    fun testZeroHasTheCurrencysDecimalPlaces() {
        assertEquals(Money.usd(0).unwrap(), Money.zero(Money.USD))
        assertEquals("0", Money.zero(Currency.getInstance("JPY")).amount.toPlainString())
    }

    @Test
    fun testZeroIsAllowed() {
        assertEquals(Money.usd(0).unwrap(), Money.usd(0).unwrap() * 5)
    }

    @Test
    fun testCentsAndDollarsMeanTheSame() {
        assertEquals(dollars("19.99"), Money.usd(1999).unwrap())
        assertEquals("19.99", Money.usd(1999).unwrap().amount.toPlainString())
    }

    @Test
    fun testEqualAmountsAreEqualWhateverTheyWereWrittenAs() {
        assertEquals(dollars("19.9"), dollars("19.90"))
        assertEquals(dollars("20"), dollars("2E+1"))
        assertEquals(dollars("19.9").hashCode(), dollars("19.90").hashCode())
    }

    @Test
    fun testRejectsANegativeAmount() {
        assertEquals(Negative(BigDecimal("-0.01")), Money.usd(-1).getError())
        assertEquals(Negative(BigDecimal("-0.01")), Money.of(BigDecimal("-0.01"), Money.USD).getError())
    }

    @Test
    fun testRejectsAFractionOfACent() {
        assertEquals(MaxDecimalPlacesExceeded(2, 3), Money.usd(BigDecimal("19.999")).getError())
        assertEquals(dollars("19.99"), Money.usd(BigDecimal("19.990")).unwrap())
    }

    @Test
    fun testUsesTheCurrencysOwnDecimalPlaces() {
        val yen = Currency.getInstance("JPY")

        assertEquals("1500", Money.of(BigDecimal("1500"), yen).unwrap().amount.toPlainString())
        assertEquals(MaxDecimalPlacesExceeded(0, 1), Money.of(BigDecimal("1500.5"), yen).getError())
    }

    @Test
    fun testRejectsADigitCountThatWouldBeCostlyToMakeExact() {
        val _ = Money.usd(BigDecimal("9".repeat(30))).unwrap()
        assertEquals(MaxWholeDigitsExceeded(30, 31), Money.usd(BigDecimal("9".repeat(31))).getError())
        assertEquals(MaxWholeDigitsExceeded(30, 1_000_000_001), Money.usd(BigDecimal("1E+1000000000")).getError())
    }

    @Test
    fun testReportsOnlyTheFirstProblem() {
        assertEquals(Negative(BigDecimal("-1.001")), Money.usd(BigDecimal("-1.001")).getError())
    }

    @Test
    fun testRejectsAddingADifferentCurrency() {
        val euros = Money.of(BigDecimal("1.00"), Currency.getInstance("EUR")).unwrap()

        assertFailsWith<IllegalArgumentException> { Money.usd(100).unwrap() + euros }
    }

    @Test
    fun testAmountsBeyondALongDoNotOverflow() {
        val price = dollars("92233720368547758.07")

        val total = price * Int.MAX_VALUE + price

        assertEquals(BigDecimal("198070406285660843962385039.36"), total.amount)
    }

    @Test
    fun testReservationTotalAddsItsLines() {
        val reservation = Reservation(
            id = ReservationId.random(),
            cartId = CartId.random(),
            cartVersion = 1,
            lines = listOf(
                ReservationLine(ProductId.random(), 2, Money.usd(1000).unwrap()),
                ReservationLine(ProductId.random(), 3, Money.usd(250).unwrap())
            ),
            expiresAt = Instant.parse("2026-01-01T12:00:00Z")
        )

        assertEquals(Money.usd(2000).unwrap(), reservation.lines[0].lineTotal)
        assertEquals(Money.usd(2750).unwrap(), reservation.total)
    }
}
