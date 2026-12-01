package io.dfox.commerce.api

import io.dfox.commerce.domain.Money as DomainMoney

/**
 * An amount of money. It's a string because a JSON number can lose precision in a browser. The
 * client does the formatting.
 *
 * @property amount a decimal string in the currency's main unit, such as `"19.99"` for dollars
 * @property currency the ISO 4217 code of its currency, such as `"USD"`
 */
data class Money(
    val amount: String,
    val currency: String
)

/**
 * Maps an amount for clients.
 *
 * @return its [Money], with as many decimal places as its currency has
 */
fun DomainMoney.toApi(): Money = Money(amount.toPlainString(), currency.currencyCode)
