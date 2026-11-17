package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.get
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.service.DomainEventFeed
import io.dfox.commerce.service.ServiceLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * The domain's events, read from each family's topic. Each flow starts with up to [recent] events
 * from each partition, as a live view needs. A record that can't be read is left out, and
 * reported to [serviceLog], since one bad record mustn't end the view.
 */
class TopicDomainEventFeed(
    private val carts: EventLog<CartEvent>,
    private val checkouts: EventLog<CheckoutEvent>,
    private val orders: EventLog<OrderEvent>,
    private val products: EventLog<ProductEvent>,
    private val stock: EventLog<InventoryEvent>,
    private val payments: EventLog<PaymentEvent>,
    private val serviceLog: ServiceLog,
    private val recent: Int = RECENT
) : DomainEventFeed {

    override fun carts(): Flow<CartEvent> = follow(carts)

    override fun checkouts(): Flow<CheckoutEvent> = follow(checkouts)

    override fun orders(): Flow<OrderEvent> = follow(orders)

    override fun products(): Flow<ProductEvent> = follow(products)

    override fun stock(): Flow<InventoryEvent> = follow(stock)

    override fun payments(): Flow<PaymentEvent> = follow(payments)

    private fun <E : Any> follow(log: EventLog<E>): Flow<E> =
        log.follow(recent).mapNotNull { record ->
            record.event.onErr { error -> serviceLog.recordError(error) }.get()
        }

    private companion object {
        /** Enough for a view that has just connected to show what happened a moment ago */
        const val RECENT = 5
    }
}
