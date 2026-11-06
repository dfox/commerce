package io.dfox.commerce.domain

import java.util.Currency

/** An amount in the currency's smallest unit, such as cents, so that arithmetic is always exact. */
data class Money(val minorUnits: Long, val currency: Currency) {
    init {
        if (minorUnits < 0) {
            throw IllegalArgumentException("Negative amount: $minorUnits")
        }
    }

    companion object {
        private val USD = Currency.getInstance("USD")

        fun usd(cents: Long) = Money(cents, USD)
    }

    operator fun plus(other: Money): Money {
        if (other.currency != currency) {
            throw IllegalArgumentException("Can't add $other to $this")
        }
        return Money(Math.addExact(minorUnits, other.minorUnits), currency)
    }

    operator fun times(quantity: Int): Money =
        Money(Math.multiplyExact(minorUnits, quantity.toLong()), currency)
}
