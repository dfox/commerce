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
    /**
     * A product at one version.
     *
     * @property product it as it was
     */
    data class Product(val product: DomainProduct) : EntityVersionView

    /**
     * An attribute at one version.
     *
     * @property attribute it as it was
     */
    data class Attribute(val attribute: DomainAttribute) : EntityVersionView

    /**
     * A family at one version.
     *
     * @property family it as it was
     */
    data class ProductFamily(val family: DomainProductFamily) : EntityVersionView

    /**
     * A showcase at one version.
     *
     * @property showcase it as it was
     */
    data class Showcase(val showcase: DomainShowcase) : EntityVersionView

    /**
     * A cart at one version.
     *
     * @property cart it as it was
     */
    data class Cart(val cart: DomainCart) : EntityVersionView

    /**
     * A checkout at one version.
     *
     * @property checkout it as it was
     */
    data class Checkout(val checkout: DomainCheckout) : EntityVersionView

    /**
     * An order at one version.
     *
     * @property order it as it was
     */
    data class Order(val order: DomainOrder) : EntityVersionView

    /**
     * A reservation at one version.
     *
     * @property reservation it as it was
     */
    data class Reservation(val reservation: DomainReservation) : EntityVersionView
}
