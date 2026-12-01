package io.dfox.commerce.api

import io.dfox.commerce.domain.sales.order.ReturnStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.sales.order.OrderReturn as DomainOrderReturn
import io.dfox.commerce.domain.sales.order.ReturnLine as DomainReturnLine

/**
 * How many of one of an order's products are coming back. Its product is named by the order's line
 * for it.
 *
 * @property productId the product
 * @property quantity how many
 * @property unitPrice what the order paid for one
 * @property lineTotal what the order paid for them all
 */
data class ReturnLine(
    val productId: Uuid,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money
)

/**
 * Items coming back from an order.
 *
 * @property id the return's ID
 * @property startedAt when it started
 * @property status STARTED, RESTOCKED, REFUNDED or REFUND_FAILED
 * @property lines what's coming back
 * @property amount what the return is worth
 */
data class OrderReturn(
    val id: Uuid,
    val startedAt: Instant,
    val status: String,
    val lines: List<ReturnLine>,
    val amount: Money
)

/**
 * Maps one of a return's lines for clients.
 *
 * @return its [ReturnLine]
 */
fun DomainReturnLine.toApi(): ReturnLine =
    ReturnLine(
        productId = productId.value,
        quantity,
        unitPrice = unitPrice.toApi(),
        lineTotal = lineTotal.toApi()
    )

/**
 * Maps a return for clients.
 *
 * @return its [OrderReturn]
 */
fun DomainOrderReturn.toApi(): OrderReturn =
    OrderReturn(
        id = id.value,
        startedAt,
        status = status.toApi(),
        lines = lines.map { it.toApi() },
        amount = amount.toApi()
    )

/** The stable code for the status */
private fun ReturnStatus.toApi(): String =
    when (this) {
        ReturnStatus.Started -> "STARTED"
        ReturnStatus.Restocked -> "RESTOCKED"
        is ReturnStatus.Refunded -> "REFUNDED"
        ReturnStatus.RefundFailed -> "REFUND_FAILED"
    }
