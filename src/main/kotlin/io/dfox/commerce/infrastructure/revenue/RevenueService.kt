package io.dfox.commerce.infrastructure.revenue

import io.dfox.commerce.domain.order.OrderId
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.order.OrderPlaced
import io.dfox.commerce.domain.order.OrderRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.filterIsInstance
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.onSubscription
import kotlinx.coroutines.launch

/** The money made from orders: what the repository holds, then kept up to date. */
class RevenueService(
    private val orderRepository: OrderRepository
) {
    private val _total = MutableStateFlow<Money?>(null)

    /** The current total and then each new one, once the repository has been read */
    val total: Flow<Money> = _total.filterNotNull()

    /**
     * Keeps the total up to date, until [scope] is cancelled. It subscribes before reading the
     * repository, so an order during the read can't be missed. An order can then be in both the
     * read and the events, including the events replayed to a new subscriber, so each is counted
     * once.
     */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        val counted = mutableSetOf<OrderId>()
        var total = Money.zero(Money.USD)

        orderRepository.events
            .onSubscription {
                // Nothing has been counted yet, and the repository holds each order once
                orderRepository.findAll().forEach { order ->
                    counted += order.id
                    total += order.total
                }
                _total.value = total
            }
            .filterIsInstance<OrderPlaced>()
            .collect { event ->
                if (counted.add(event.orderId)) {
                    total += event.total
                    _total.value = total
                }
            }
    }
}
