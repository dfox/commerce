package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.Money
import kotlin.time.Instant

/**
 * Items coming back from an order.
 *
 * @property id the return's ID
 * @property lines what's coming back, which is never empty
 * @property startedAt when the order accepted it
 * @property status how far it has got
 */
data class OrderReturn(
    val id: ReturnId,
    val lines: List<ReturnLine>,
    val startedAt: Instant,
    val status: ReturnStatus
) {
    /** What the return is worth, at the prices the order paid */
    val amount: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)
}
