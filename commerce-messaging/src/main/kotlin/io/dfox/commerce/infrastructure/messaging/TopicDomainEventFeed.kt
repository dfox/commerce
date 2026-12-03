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
import io.dfox.commerce.service.Recorded
import io.dfox.commerce.service.ServiceLog
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.mapNotNull

/**
 * The domain's events, read from each family's topic, with the actor and via each record was
 * written with. Each flow starts with a few recent events from each partition, as a live view
 * needs. A record that can't be read is left out, and reported, since one bad record mustn't end
 * the view.
 *
 * @param carts the carts' topic
 * @param checkouts the checkouts' topic
 * @param orders the orders' topic
 * @param products the products' topic
 * @param stock the stock's topic
 * @param payments the payment processor's webhooks
 * @param serviceLog where a record that can't be read is reported
 * @param recent how many events each flow starts with from each partition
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

    /** Follows the carts' topic */
    override fun carts(): Flow<Recorded<CartEvent>> = follow(carts)

    /** Follows the checkouts' topic */
    override fun checkouts(): Flow<Recorded<CheckoutEvent>> = follow(checkouts)

    /** Follows the orders' topic */
    override fun orders(): Flow<Recorded<OrderEvent>> = follow(orders)

    /** Follows the products' topic */
    override fun products(): Flow<Recorded<ProductEvent>> = follow(products)

    /** Follows the stock topic */
    override fun stock(): Flow<Recorded<InventoryEvent>> = follow(stock)

    /** Follows the payment processor's webhooks */
    override fun payments(): Flow<Recorded<PaymentEvent>> = follow(payments)

    /**
     * The events in [log], each with who it was for, from a few recent ones on, leaving out and
     * reporting what can't be read
     */
    private fun <E : Any> follow(log: EventLog<E>): Flow<Recorded<E>> =
        log.follow(recent).mapNotNull { record ->
            record.event.onErr { error -> serviceLog.recordError(error) }.get()?.let(record::recorded)
        }

    private companion object {
        /** Enough for a view that has just connected to show what happened a moment ago */
        const val RECENT = 5
    }
}
