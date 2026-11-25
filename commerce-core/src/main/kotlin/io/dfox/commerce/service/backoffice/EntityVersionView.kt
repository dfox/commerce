package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.attribute.Attribute as DomainAttribute
import io.dfox.commerce.domain.catalog.family.ProductFamily as DomainProductFamily
import io.dfox.commerce.domain.catalog.product.Product as DomainProduct
import io.dfox.commerce.domain.catalog.showcase.Showcase as DomainShowcase
import io.dfox.commerce.domain.inventory.Reservation as DomainReservation
import io.dfox.commerce.domain.sales.cart.Cart as DomainCart
import io.dfox.commerce.domain.sales.checkout.Checkout as DomainCheckout
import io.dfox.commerce.domain.sales.order.Order as DomainOrder

/** An entity as it was at one version, rebuilt from its events up to that one */
sealed interface EntityVersionView {
    data class Product(val product: DomainProduct) : EntityVersionView

    data class Attribute(val attribute: DomainAttribute) : EntityVersionView

    data class ProductFamily(val family: DomainProductFamily) : EntityVersionView

    data class Showcase(val showcase: DomainShowcase) : EntityVersionView

    data class Cart(val cart: DomainCart) : EntityVersionView

    data class Checkout(val checkout: DomainCheckout) : EntityVersionView

    data class Order(val order: DomainOrder) : EntityVersionView

    data class Reservation(val reservation: DomainReservation) : EntityVersionView
}
