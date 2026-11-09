package io.dfox.commerce.api

import io.dfox.commerce.domain.sales.order.ReturnStatus
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.sales.order.OrderReturn as DomainOrderReturn
import io.dfox.commerce.domain.sales.order.ReturnLine as DomainReturnLine

/** A line's product is named by the order's line for it */
data class ReturnLine(
    val productId: Uuid,
    val quantity: Int,
    val unitPrice: Money,
    val lineTotal: Money
)

/** [status] is one of STARTED, RESTOCKED, REFUNDED or REFUND_FAILED */
data class OrderReturn(
    val id: Uuid,
    val startedAt: Instant,
    val status: String,
    val lines: List<ReturnLine>,
    val amount: Money
)

fun DomainReturnLine.toApi(): ReturnLine =
    ReturnLine(
        productId = productId.value,
        quantity,
        unitPrice = unitPrice.toApi(),
        lineTotal = lineTotal.toApi()
    )

fun DomainOrderReturn.toApi(): OrderReturn =
    OrderReturn(
        id = id.value,
        startedAt,
        status = status.toApi(),
        lines = lines.map { it.toApi() },
        amount = amount.toApi()
    )

private fun ReturnStatus.toApi(): String =
    when (this) {
        ReturnStatus.Started -> "STARTED"
        ReturnStatus.Restocked -> "RESTOCKED"
        is ReturnStatus.Refunded -> "REFUNDED"
        ReturnStatus.RefundFailed -> "REFUND_FAILED"
    }
