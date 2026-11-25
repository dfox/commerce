package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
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

/**
 * Every event an entity has had, oldest first, read from where its events are kept for good,
 * rather than from a repository's copy. That can be slow, since it's for looking into one entity,
 * not for serving shoppers. Each is empty for an entity that has had no events.
 */
interface EntityEvents {
    suspend fun findProductEvents(id: ProductId): List<ProductEvent>

    suspend fun findAttributeEvents(id: AttributeId): List<AttributeEvent>

    suspend fun findProductFamilyEvents(id: ProductFamilyId): List<ProductFamilyEvent>

    suspend fun findShowcaseEvents(id: ShowcaseId): List<ShowcaseEvent>

    suspend fun findCartEvents(id: CartId): List<CartEvent>

    suspend fun findCheckoutEvents(id: CheckoutId): List<CheckoutEvent>

    suspend fun findOrderEvents(id: OrderId): List<OrderEvent>

    suspend fun findReservationEvents(id: ReservationId): List<ReservationEvent>
}
