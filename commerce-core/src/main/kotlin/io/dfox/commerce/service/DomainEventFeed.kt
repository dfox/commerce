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
    fun carts(): Flow<CartEvent>

    fun checkouts(): Flow<CheckoutEvent>

    fun orders(): Flow<OrderEvent>

    fun products(): Flow<ProductEvent>

    fun stock(): Flow<InventoryEvent>

    /** What the payment processor did, and each call it refused */
    fun payments(): Flow<PaymentEvent>
}
