package io.dfox.commerce.api

import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.service.backoffice.EntityVersionView
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.catalog.attribute.Attribute as DomainAttribute
import io.dfox.commerce.domain.catalog.family.ProductFamily as DomainProductFamily
import io.dfox.commerce.domain.catalog.product.Product as DomainProduct
import io.dfox.commerce.domain.catalog.showcase.Showcase as DomainShowcase
import io.dfox.commerce.domain.inventory.Reservation as DomainReservation
import io.dfox.commerce.domain.sales.cart.Cart as DomainCart
import io.dfox.commerce.domain.sales.checkout.Checkout as DomainCheckout
import io.dfox.commerce.domain.sales.order.Order as DomainOrder

/**
 * An entity as it was at one [version], for the admin's log of it. A stable [type] says which kind
 * it is, and each holds the aggregate's own state, with any text in the language the client asked
 * for. frontend/src/events/entityVersion.ts mirrors this.
 */
sealed class EntityVersion(val type: String) {
    abstract val id: Uuid
    abstract val version: Int

    /**
     * [attributes] are each attribute's values, by the attribute's ID, and [familyId] is the family
     * it joined, or null if it hasn't
     */
    data class Product(
        override val id: Uuid,
        override val version: Int,
        val sku: String,
        val name: String,
        val description: String,
        val price: Money,
        val attributes: Map<Uuid, List<String>>,
        val familyId: Uuid?
    ): EntityVersion("Product")

    /** [names] are keyed by language tag */
    data class Attribute(
        override val id: Uuid,
        override val version: Int,
        val createdAt: Instant,
        val name: String,
        val names: Map<String, String>
    ): EntityVersion("Attribute")

    /**
     * [attributes] are what its products differ by, and each of [products] has a value for each of
     * them, by the attribute's ID
     */
    data class ProductFamily(
        override val id: Uuid,
        override val version: Int,
        val createdAt: Instant,
        val name: String,
        val description: String,
        val attributes: List<Uuid>,
        val products: List<FamilyProduct>
    ): EntityVersion("ProductFamily") {
        data class FamilyProduct(val productId: Uuid, val values: Map<Uuid, String>)
    }

    /** [products] are in the order they show */
    data class Showcase(
        override val id: Uuid,
        override val version: Int,
        val createdAt: Instant,
        val name: String,
        val products: List<Uuid>
    ): EntityVersion("Showcase")

    /** [checkoutId] is the checkout holding the cart, or null if none is */
    data class Cart(
        override val id: Uuid,
        override val version: Int,
        val updatedAt: Instant,
        val items: List<Item>,
        val checkoutId: Uuid?
    ): EntityVersion("Cart") {
        data class Item(
            val productId: Uuid,
            val productVersion: Int,
            val quantity: Int,
            val updatedAt: Instant
        )
    }

    /**
     * [status] is one of ACTIVE, COMPLETING, COMPLETED or ENDED, and [endReason] is CANCELLED,
     * EXPIRED or CART_CHANGED when it ended
     */
    data class Checkout(
        override val id: Uuid,
        override val version: Int,
        val cartId: Uuid,
        val cartVersion: Int,
        val reservationId: Uuid,
        val lines: List<Line>,
        val total: Money,
        val expiresAt: Instant,
        val status: String,
        val endReason: String?,
        val completionBeganAt: Instant?
    ): EntityVersion("Checkout") {
        data class Line(
            val productId: Uuid,
            val quantity: Int,
            val unitPrice: Money,
            val lineTotal: Money
        )
    }

    data class Order(
        override val id: Uuid,
        override val version: Int,
        val cartId: Uuid,
        val placedAt: Instant,
        val captureId: String,
        val lines: List<OrderLine>,
        val total: Money,
        val returns: List<OrderReturn>
    ): EntityVersion("Order")

    /**
     * [status] is one of HOLDING, ACTIVE, PINNED, COMMITTED or RELEASED, and [releaseReason] is
     * REQUESTED or EXPIRED when it was released
     */
    data class Reservation(
        override val id: Uuid,
        override val version: Int,
        val holder: String,
        val requestedAt: Instant,
        val expiresAt: Instant,
        val lines: List<ReservationLine>,
        val status: String,
        val releaseReason: String?
    ): EntityVersion("Reservation")
}

fun EntityVersionView.toApi(languages: List<Locale.LanguageRange>): EntityVersion =
    when (this) {
        is EntityVersionView.Product -> product.toEntityVersion(languages)
        is EntityVersionView.Attribute -> attribute.toEntityVersion(languages)
        is EntityVersionView.ProductFamily -> family.toEntityVersion(languages)
        is EntityVersionView.Showcase -> showcase.toEntityVersion()
        is EntityVersionView.Cart -> cart.toEntityVersion()
        is EntityVersionView.Checkout -> checkout.toEntityVersion()
        is EntityVersionView.Order -> order.toEntityVersion(languages)
        is EntityVersionView.Reservation -> reservation.toEntityVersion()
    }

private fun DomainProduct.toEntityVersion(languages: List<Locale.LanguageRange>): EntityVersion =
    translations.textFor(languages).let { text ->
        EntityVersion.Product(
            id = id.value,
            version,
            sku = sku.value,
            name = text.name,
            description = text.description,
            price = price.toApi(),
            attributes = attributes.toInput().mapKeys { (attributeId, _) -> attributeId.value },
            familyId = familyId?.value
        )
    }

private fun DomainAttribute.toEntityVersion(languages: List<Locale.LanguageRange>): EntityVersion =
    EntityVersion.Attribute(
        id = id.value,
        version,
        createdAt,
        name = names.nameFor(languages),
        names = names.byLocale.entries.associate { (locale, name) -> locale.toLanguageTag() to name }
    )

private fun DomainProductFamily.toEntityVersion(languages: List<Locale.LanguageRange>): EntityVersion =
    translations.textFor(languages).let { text ->
        EntityVersion.ProductFamily(
            id = id.value,
            version,
            createdAt,
            name = text.name,
            description = text.description,
            attributes = attributes.map { it.value },
            products = products.map { product ->
                EntityVersion.ProductFamily.FamilyProduct(product.productId.value, product.values.toApi())
            }
        )
    }

private fun DomainShowcase.toEntityVersion(): EntityVersion =
    EntityVersion.Showcase(
        id = id.value,
        version,
        createdAt,
        name = name.value,
        products = products.map { it.value }
    )

private fun DomainCart.toEntityVersion(): EntityVersion =
    EntityVersion.Cart(
        id = id.value,
        version,
        updatedAt,
        items = items.map { item ->
            EntityVersion.Cart.Item(
                productId = item.productId.value,
                item.productVersion,
                item.quantity,
                item.updatedAt
            )
        },
        checkoutId = checkoutId?.value
    )

private fun DomainCheckout.toEntityVersion(): EntityVersion =
    EntityVersion.Checkout(
        id = id.value,
        version,
        cartId = cartId.value,
        cartVersion,
        reservationId = reservationId.value,
        lines = lines.map { line ->
            EntityVersion.Checkout.Line(
                productId = line.productId.value,
                line.quantity,
                unitPrice = line.unitPrice.toApi(),
                lineTotal = line.lineTotal.toApi()
            )
        },
        total = total.toApi(),
        expiresAt,
        status = when (status) {
            CheckoutStatus.Active -> "ACTIVE"
            CheckoutStatus.Completing -> "COMPLETING"
            CheckoutStatus.Completed -> "COMPLETED"
            is CheckoutStatus.Ended -> "ENDED"
        },
        endReason = (status as? CheckoutStatus.Ended)?.reason?.name,
        completionBeganAt
    )

private fun DomainOrder.toEntityVersion(languages: List<Locale.LanguageRange>): EntityVersion =
    EntityVersion.Order(
        id = id.value,
        version,
        cartId = cartId.value,
        placedAt,
        captureId,
        lines = lines.map { line -> line.toApi(languages, returnable = returnableQuantity(line.productId)) },
        total = total.toApi(),
        returns = returns.map { it.toApi() }
    )

private fun DomainReservation.toEntityVersion(): EntityVersion =
    EntityVersion.Reservation(
        id = id.value,
        version,
        holder,
        requestedAt,
        expiresAt,
        lines = lines.map { it.toApi() },
        status = when (status) {
            ReservationStatus.Holding -> "HOLDING"
            ReservationStatus.Active -> "ACTIVE"
            ReservationStatus.Pinned -> "PINNED"
            ReservationStatus.Committed -> "COMMITTED"
            is ReservationStatus.Released -> "RELEASED"
        },
        releaseReason = (status as? ReservationStatus.Released)?.reason?.name
    )
