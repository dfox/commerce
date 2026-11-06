package io.dfox.commerce.domain

import java.util.Currency
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import kotlin.uuid.Uuid

class MoneyTest {

    @Test
    fun testAddsAmounts() {
        assertEquals(Money.usd(350), Money.usd(100) + Money.usd(250))
    }

    @Test
    fun testMultipliesByAQuantity() {
        assertEquals(Money.usd(1999 * 3), Money.usd(1999) * 3)
    }

    @Test
    fun testZeroIsAllowed() {
        assertEquals(Money.usd(0), Money.usd(0) * 5)
    }

    @Test
    fun testRejectsANegativeAmount() {
        assertFailsWith<IllegalArgumentException> { Money.usd(-1) }
    }

    @Test
    fun testRejectsAddingADifferentCurrency() {
        val euros = Money(100, Currency.getInstance("EUR"))

        assertFailsWith<IllegalArgumentException> { Money.usd(100) + euros }
    }

    @Test
    fun testAddingFailsRatherThanOverflows() {
        assertFailsWith<ArithmeticException> { Money.usd(Long.MAX_VALUE) + Money.usd(1) }
    }

    @Test
    fun testMultiplyingFailsRatherThanOverflows() {
        assertFailsWith<ArithmeticException> { Money.usd(Long.MAX_VALUE) * 2 }
    }

    @Test
    fun testReservationTotalAddsItsLines() {
        val reservation = Reservation(
            Uuid.random(),
            Uuid.random(),
            1,
            listOf(
                ReservationLine(Uuid.random(), 2, Money.usd(1000)),
                ReservationLine(Uuid.random(), 3, Money.usd(250))
            ),
            Instant.parse("2026-01-01T12:00:00Z")
        )

        assertEquals(Money.usd(2000), reservation.lines[0].lineTotal)
        assertEquals(Money.usd(2750), reservation.total)
    }
}
