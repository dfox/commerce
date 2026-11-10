package io.dfox.commerce.infrastructure.reporting

import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.EventCodecs
import io.dfox.commerce.service.ServiceLog
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * The money made from orders, less refunds, kept up to date from what sales publishes. A
 * subscription can hand it an event twice, so it counts each sale and refund once.
 */
class RevenueService(salesLog: EventLog, serviceLog: ServiceLog) {
    private val counted = mutableSetOf<OrderId>()

    private val refunded = mutableSetOf<ReturnId>()

    private val _total = MutableStateFlow(Money.zero(Money.USD))

    /** The current total and then each new one */
    val total: StateFlow<Money> = _total.asStateFlow()

    val subscription = Subscription("revenue", salesLog, EventCodecs.sales, serviceLog) { event -> Ok(apply(event)) }

    private fun apply(event: SalesIntegrationEvent) {
        when (event) {
            is SaleRecorded -> if (counted.add(event.orderId)) _total.value += event.total
            is RefundIssued -> if (refunded.add(event.returnId)) _total.value -= event.amount
            is CheckoutPaid, is ReturnAccepted, is RefundRequested -> Unit
        }
    }
}
