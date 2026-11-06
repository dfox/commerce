package io.dfox.commerce.api

import io.dfox.commerce.domain.Money as DomainMoney

/** [amount] is in the [currency]'s smallest unit, such as cents. The client does the formatting. */
data class Money(
    val amount: Long,
    val currency: String
)

fun DomainMoney.toApi(): Money = Money(minorUnits, currency.currencyCode)
