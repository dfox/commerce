package io.dfox.commerce.domain

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.maxDecimalPlaces
import io.dfox.commerce.validation.maxWholeDigits
import io.dfox.commerce.validation.notNegative
import java.math.BigDecimal
import java.util.*

/**
 * An amount in the currency's main unit, such as dollars. It's always held to the currency's
 * number of decimal places, so that arithmetic is exact, nothing can overflow, and amounts that
 * are equal are `equals`, which BigDecimal alone doesn't promise for `19.9` and `19.90`.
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

    companion object {
        val USD: Currency = Currency.getInstance("USD")

        /**
         * At most this many digits before the decimal point. This isn't a limit on prices: it
         * stops a tiny input such as `1e1000000000` from taking a huge amount of memory to make
         * exact.
         */
        private const val MAX_WHOLE_DIGITS = 30

        fun of(amount: BigDecimal, currency: Currency): Result<Money, ValidationError> =
            notNegative(amount)
                .andThen { maxWholeDigits(amount, MAX_WHOLE_DIGITS) }
                .andThen { maxDecimalPlaces(amount, currency.defaultFractionDigits) }
                .andThen { validAmount ->
                    Ok(Money(validAmount.setScale(currency.defaultFractionDigits), currency))
                }

        /** Zero is always a valid amount, in any currency */
        fun zero(currency: Currency): Money =
            Money(BigDecimal.ZERO.setScale(currency.defaultFractionDigits), currency)

        fun usd(amount: BigDecimal) = of(amount, USD)

        fun usd(cents: Long) = of(BigDecimal.valueOf(cents, USD.defaultFractionDigits), USD)
    }

    operator fun plus(other: Money): Money {
        if (other.currency != currency) {
            throw IllegalArgumentException("Can't add $other to $this")
        }
        return Money(amount + other.amount, currency)
    }

    /**
     * Takes away an amount that was added before, such as a refund from what an order took.
     *
     * @throws IllegalArgumentException if the result would be negative, which only a bug can cause
     */
    operator fun minus(other: Money): Money {
        if (other.currency != currency) {
            throw IllegalArgumentException("Can't take $other from $this")
        }
        return Money(amount - other.amount, currency)
    }

    operator fun times(quantity: Int): Money =
        Money(amount * BigDecimal.valueOf(quantity.toLong()), currency)
}
