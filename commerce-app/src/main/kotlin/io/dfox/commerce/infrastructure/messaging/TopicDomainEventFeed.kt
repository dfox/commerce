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
    private val carts: EventLog,
    private val checkouts: EventLog,
    private val orders: EventLog,
    private val products: EventLog,
    private val stock: EventLog,
    private val payments: EventLog,
    private val serviceLog: ServiceLog,
    private val recent: Int = RECENT
) : DomainEventFeed {

    override fun carts(): Flow<CartEvent> = follow(carts, EventCodecs.carts)

    override fun checkouts(): Flow<CheckoutEvent> = follow(checkouts, EventCodecs.checkouts)

    override fun orders(): Flow<OrderEvent> = follow(orders, EventCodecs.orders)

    override fun products(): Flow<ProductEvent> = follow(products, EventCodecs.products)

    override fun stock(): Flow<InventoryEvent> = follow(stock, EventCodecs.stock)

    override fun payments(): Flow<PaymentEvent> = follow(payments, EventCodecs.paymentWebhooks)

    private fun <E : Any> follow(log: EventLog, codec: EventCodec<E>): Flow<E> =
        log.follow(recent).mapNotNull { record ->
            codec.decode(record.value).onErr { error -> serviceLog.recordError(error) }.get()
        }

    private companion object {
        /** Enough for a view that has just connected to show what happened a moment ago */
        const val RECENT = 5
    }
}
