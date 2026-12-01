package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.money
import java.math.BigDecimal
import java.util.*

/**
 * An amount of money in a currency. It's always held to the currency's number of decimal places,
 * so that arithmetic is exact, nothing can overflow, and amounts that are equal are `equals`, which
 * BigDecimal alone doesn't promise for `19.9` and `19.90`. It's never negative.
 *
 * @property amount the amount in the currency's main unit, such as dollars
 * @property currency the currency
 */
@ConsistentCopyVisibility
data class Money private constructor(val amount: BigDecimal, val currency: Currency) {
    init {
        if (amount.signum() < 0) {
            throw IllegalArgumentException("Negative amount: $amount")
        }
        if (amount.scale() != currency.defaultFractionDigits) {
            throw IllegalArgumentException("Wrong number of decimal places for $currency: $amount")
        }
    }

    /** Makes amounts, from input or that can't fail */
    companion object {
        /** US dollars, which every price is in */
        val USD: Currency = Currency.getInstance("USD")

        /**
         * Makes an amount from input.
         *
         * @param amount the amount in the currency's main unit
         * @param currency the currency
         * @return the amount, or the [ValidationError] saying why it isn't a valid amount of
         * [currency], such as being negative or having too many decimal places
         */
        fun of(amount: BigDecimal, currency: Currency): Result<Money, ValidationError> =
            money(amount, currency).map { validAmount -> Money(validAmount, currency) }

        /**
         * Makes zero, which is always a valid amount, so this can't fail.
         *
         * @param currency the currency
         * @return zero in [currency]
         */
        fun zero(currency: Currency): Money =
            Money(BigDecimal.ZERO.setScale(currency.defaultFractionDigits), currency)

        /**
         * Makes an amount of dollars from input.
         *
         * @param amount the amount in dollars
         * @return the amount, or the [ValidationError] saying why it isn't valid
         */
        fun usd(amount: BigDecimal): Result<Money, ValidationError> = of(amount, USD)

        /**
         * Makes an amount of dollars from a number of cents.
         *
         * @param cents the amount in cents
         * @return the amount, or the [ValidationError] saying why it isn't valid, such as being
         * negative
         */
        fun usd(cents: Long): Result<Money, ValidationError> = of(BigDecimal.valueOf(cents, USD.defaultFractionDigits), USD)
    }

    /**
     * Adds two amounts in the same currency.
     *
     * @param other the amount to add
     * @return the total
     * @throws IllegalArgumentException if [other] is in another currency, which only a bug can cause
     */
    operator fun plus(other: Money): Money {
        if (other.currency != currency) {
            throw IllegalArgumentException("Can't add $other to $this")
        }
        return Money(amount + other.amount, currency)
    }

    /**
     * Takes away an amount that was added before, such as a refund from what an order took.
     *
     * @param other the amount to take away
     * @return what's left
     * @throws IllegalArgumentException if [other] is in another currency, or the result would be
     * negative, which only a bug can cause
     */
    operator fun minus(other: Money): Money {
        if (other.currency != currency) {
            throw IllegalArgumentException("Can't take $other from $this")
        }
        return Money(amount - other.amount, currency)
    }

    /**
     * Multiplies an amount, such as a unit price by a quantity.
     *
     * @param quantity how many
     * @return the amount [quantity] times over
     */
    operator fun times(quantity: Int): Money =
        Money(amount * BigDecimal.valueOf(quantity.toLong()), currency)
}
