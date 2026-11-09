package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.Money
import kotlin.time.Instant

/** Items coming back from an order. [lines] are never empty. */
data class OrderReturn(
    val id: ReturnId,
    val lines: List<ReturnLine>,
    val startedAt: Instant,
    val status: ReturnStatus
) {
    val amount: Money
        get() = lines.map { it.lineTotal }.reduce(Money::plus)

    /** Whether there's still something to do, which a stopped return can be resumed from */
    val isFinished: Boolean
        get() = status is ReturnStatus.Refunded || status == ReturnStatus.RefundFailed
}
