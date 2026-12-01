package io.dfox.commerce.service

import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import kotlinx.coroutines.flow.Flow

/**
 * The domain's events as they happen, for a live view such as the event log in the UI. Each flow
 * starts with some recent events and then follows new ones, and is kept apart from the others so
 * that a mapping over one family can be exhaustive.
 */
interface DomainEventFeed {
    /**
     * Follows the carts' events.
     *
     * @return some recent events, then each new one
     */
    fun carts(): Flow<CartEvent>

    /**
     * Follows the checkouts' events.
     *
     * @return some recent events, then each new one
     */
    fun checkouts(): Flow<CheckoutEvent>

    /**
     * Follows the orders' events.
     *
     * @return some recent events, then each new one
     */
    fun orders(): Flow<OrderEvent>

    /**
     * Follows the products' events.
     *
     * @return some recent events, then each new one
     */
    fun products(): Flow<ProductEvent>

    /**
     * Follows each product's stock events.
     *
     * @return some recent events, then each new one
     */
    fun stock(): Flow<InventoryEvent>

    /**
     * Follows what the payment processor did, and each call it refused.
     *
     * @return some recent events, then each new one
     */
    fun payments(): Flow<PaymentEvent>
}
