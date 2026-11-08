package io.dfox.commerce.api

import io.dfox.commerce.domain.Money as DomainMoney

/**
 * [amount] is a decimal string in the [currency]'s main unit, such as `"19.99"` for dollars. It's a
 * string because a JSON number can lose precision in a browser. The client does the formatting.
 */
data class Money(
    val amount: String,
    val currency: String
)

fun DomainMoney.toApi(): Money = Money(amount.toPlainString(), currency.currencyCode)
