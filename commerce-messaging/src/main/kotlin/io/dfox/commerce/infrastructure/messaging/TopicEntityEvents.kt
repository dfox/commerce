package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import com.github.michaelbull.result.get
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.service.Recorded
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.EntityEvents
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.flow.toList

/**
 * Each entity's events, read from its aggregate's topic, which keeps them for good. An entity's
 * events are all in the stream its ID goes to, so only that one is read, but it's read from the
 * start, since a topic can't be read by key. That's fine for looking into one entity, and is why
 * nothing else reads this way. Each event comes with the actor and via its record was written
 * with. Fenced records are left out, as every read leaves them out, and a record that can't be read
 * is left out and reported.
 *
 * @param products the products' topic
 * @param attributes the attributes' topic
 * @param productFamilies the product families' topic
 * @param showcases the showcases' topic
 * @param carts the carts' topic
 * @param checkouts the checkouts' topic
 * @param orders the orders' topic
 * @param reservations the reservations' topic
 * @param serviceLog where a record that can't be read is reported
 */
class TopicEntityEvents(
    private val products: EventLog<ProductEvent>,
    private val attributes: EventLog<AttributeEvent>,
    private val productFamilies: EventLog<ProductFamilyEvent>,
    private val showcases: EventLog<ShowcaseEvent>,
    private val carts: EventLog<CartEvent>,
    private val checkouts: EventLog<CheckoutEvent>,
    private val orders: EventLog<OrderEvent>,
    private val reservations: EventLog<ReservationEvent>,
    private val serviceLog: ServiceLog
) : EntityEvents {

    /** Reads a product's events from its topic, in the one stream they're in */
    override suspend fun findProductEvents(id: ProductId): List<Recorded<ProductEvent>> = eventsOf(products, id.toString())

    /** Reads an attribute's events from its topic, in the one stream they're in */
    override suspend fun findAttributeEvents(id: AttributeId): List<Recorded<AttributeEvent>> = eventsOf(attributes, id.toString())

    /** Reads a family's events from its topic, in the one stream they're in */
    override suspend fun findProductFamilyEvents(id: ProductFamilyId): List<Recorded<ProductFamilyEvent>> =
        eventsOf(productFamilies, id.toString())

    /** Reads a showcase's events from its topic, in the one stream they're in */
    override suspend fun findShowcaseEvents(id: ShowcaseId): List<Recorded<ShowcaseEvent>> = eventsOf(showcases, id.toString())

    /** Reads a cart's events from its topic, in the one stream they're in */
    override suspend fun findCartEvents(id: CartId): List<Recorded<CartEvent>> = eventsOf(carts, id.toString())

    /** Reads a checkout's events from its topic, in the one stream they're in */
    override suspend fun findCheckoutEvents(id: CheckoutId): List<Recorded<CheckoutEvent>> = eventsOf(checkouts, id.toString())

    /** Reads an order's events from its topic, in the one stream they're in */
    override suspend fun findOrderEvents(id: OrderId): List<Recorded<OrderEvent>> = eventsOf(orders, id.toString())

    /** Reads a reservation's events from its topic, in the one stream they're in */
    override suspend fun findReservationEvents(id: ReservationId): List<Recorded<ReservationEvent>> = eventsOf(reservations, id.toString())

    /** The events in [log] with [key], each with who it was for, in the order they were written */
    private suspend fun <E : Any> eventsOf(log: EventLog<E>, key: String): List<Recorded<E>> {
        val stream = log.streamOfKey(key)
        return log.readAll(streams = { it == stream })
            .filter { record -> record.key == key }
            .mapNotNull { record ->
                record.event.onErr { error -> serviceLog.recordError(error) }.get()?.let(record::recorded)
            }
            .toList()
    }
}
