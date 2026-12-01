package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent

/**
 * One event from an entity's log. Each family is sealed only on its own, so the event stays in
 * its family, where mapping it can be exhaustive.
 */
sealed interface EntityEvent {
    /** Where it comes in the entity's events */
    val sequenceNumber: Int

    /**
     * A product's event.
     *
     * @property event the event
     */
    data class Product(val event: ProductEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }

    /**
     * An attribute's event.
     *
     * @property event the event
     */
    data class Attribute(val event: AttributeEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }

    /**
     * A family's event.
     *
     * @property event the event
     */
    data class ProductFamily(val event: ProductFamilyEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }

    /**
     * A showcase's event.
     *
     * @property event the event
     */
    data class Showcase(val event: ShowcaseEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }

    /**
     * A cart's event.
     *
     * @property event the event
     */
    data class Cart(val event: CartEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }

    /**
     * A checkout's event.
     *
     * @property event the event
     */
    data class Checkout(val event: CheckoutEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }

    /**
     * An order's event.
     *
     * @property event the event
     */
    data class Order(val event: OrderEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }

    /**
     * A reservation's event.
     *
     * @property event the event
     */
    data class Reservation(val event: ReservationEvent) : EntityEvent {
        override val sequenceNumber get() = event.sequenceNumber
    }
}
