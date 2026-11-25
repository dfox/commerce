package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId

/**
 * An entity whose log the admin can read: which kind of aggregate it is, with its ID as that
 * kind's own type, so each kind reads its own repository and a `when` over them stays exhaustive
 */
sealed interface EntityRef {
    data class Product(val id: ProductId) : EntityRef

    data class Attribute(val id: AttributeId) : EntityRef

    data class ProductFamily(val id: ProductFamilyId) : EntityRef

    data class Showcase(val id: ShowcaseId) : EntityRef

    data class Cart(val id: CartId) : EntityRef

    data class Checkout(val id: CheckoutId) : EntityRef

    data class Order(val id: OrderId) : EntityRef

    data class Reservation(val id: ReservationId) : EntityRef
}
