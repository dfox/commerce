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
import io.dfox.commerce.service.Recorded

/**
 * Every event an entity has had, oldest first, read from where its events are kept for good,
 * rather than from a repository's copy. That can be slow, since it's for looking into one entity,
 * not for serving shoppers. Each is empty for an entity that has had no events.
 */
interface EntityEvents {
    /**
     * Finds every event a product has had.
     *
     * @param id the product's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findProductEvents(id: ProductId): List<Recorded<ProductEvent>>

    /**
     * Finds every event an attribute has had.
     *
     * @param id the attribute's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findAttributeEvents(id: AttributeId): List<Recorded<AttributeEvent>>

    /**
     * Finds every event a family has had.
     *
     * @param id the family's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findProductFamilyEvents(id: ProductFamilyId): List<Recorded<ProductFamilyEvent>>

    /**
     * Finds every event a showcase has had.
     *
     * @param id the showcase's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findShowcaseEvents(id: ShowcaseId): List<Recorded<ShowcaseEvent>>

    /**
     * Finds every event a cart has had.
     *
     * @param id the cart's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findCartEvents(id: CartId): List<Recorded<CartEvent>>

    /**
     * Finds every event a checkout has had.
     *
     * @param id the checkout's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findCheckoutEvents(id: CheckoutId): List<Recorded<CheckoutEvent>>

    /**
     * Finds every event an order has had.
     *
     * @param id the order's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findOrderEvents(id: OrderId): List<Recorded<OrderEvent>>

    /**
     * Finds every event a reservation has had.
     *
     * @param id the reservation's ID
     * @return its events, oldest first, each with who it was for, or an empty list if it has had none
     */
    suspend fun findReservationEvents(id: ReservationId): List<Recorded<ReservationEvent>>
}
