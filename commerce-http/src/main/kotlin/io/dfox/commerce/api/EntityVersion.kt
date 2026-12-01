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
 * An entity as it was at one [version], for the admin's log of it. Each holds the aggregate's own
 * state, with any text in the language the client asked for. frontend/src/events/types.ts mirrors
 * this.
 *
 * @property type a stable name for which kind of entity it is
 */
sealed class EntityVersion(val type: String) {
    /** The entity's ID */
    abstract val id: Uuid
    /** The sequence number of its latest event at this point */
    abstract val version: Int

    /**
     * A product.
     *
     * @property sku the code the shop knows it by
     * @property name its name
     * @property description its description
     * @property price what it costs
     * @property attributes each attribute's values, by the attribute's ID
     * @property familyId the family it joined, or null if it hasn't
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

    /**
     * An attribute that products can have values for.
     *
     * @property createdAt when it was made
     * @property name its name
     * @property names its name in each language, by language tag
     */
    data class Attribute(
        override val id: Uuid,
        override val version: Int,
        val createdAt: Instant,
        val name: String,
        val names: Map<String, String>
    ): EntityVersion("Attribute")

    /**
     * A family of products that differ only by some attributes.
     *
     * @property createdAt when it was made
     * @property name its name
     * @property description its description
     * @property attributes what its products differ by
     * @property products its products, with their values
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
        /**
         * A product in a family.
         *
         * @property productId the product
         * @property values its value for each of the family's attributes, by the attribute's ID
         */
        data class FamilyProduct(val productId: Uuid, val values: Map<Uuid, String>)
    }

    /**
     * Products the shop puts in front of shoppers, in order, such as on its home page.
     *
     * @property createdAt when it was made
     * @property name what it's found by
     * @property products its products, in the order they show
     */
    data class Showcase(
        override val id: Uuid,
        override val version: Int,
        val createdAt: Instant,
        val name: String,
        val products: List<Uuid>
    ): EntityVersion("Showcase")

    /**
     * A shopper's cart.
     *
     * @property updatedAt when it last changed
     * @property items what it holds
     * @property checkoutId the checkout holding the cart, or null if none is
     */
    data class Cart(
        override val id: Uuid,
        override val version: Int,
        val updatedAt: Instant,
        val items: List<Item>,
        val checkoutId: Uuid?
    ): EntityVersion("Cart") {
        /**
         * One product in a cart.
         *
         * @property productId the product
         * @property productVersion the product's version the shopper last saw
         * @property quantity how many
         * @property updatedAt when it last changed
         */
        data class Item(
            val productId: Uuid,
            val productVersion: Int,
            val quantity: Int,
            val updatedAt: Instant
        )
    }

    /**
     * A checkout of a cart.
     *
     * @property cartId the cart
     * @property cartVersion the cart's version when it started
     * @property reservationId the reservation that holds its stock
     * @property lines what's being bought, at fixed prices
     * @property total what the shopper pays
     * @property expiresAt when it runs out, unless it's being paid for
     * @property status ACTIVE, COMPLETING, COMPLETED or ENDED
     * @property endReason CANCELLED, EXPIRED or CART_CHANGED when it ended, or null otherwise
     * @property completionBeganAt when paying for it began, or null if it isn't being paid for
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
        /**
         * One product being bought in a checkout.
         *
         * @property productId the product
         * @property quantity how many
         * @property unitPrice what one costs
         * @property lineTotal what they all cost
         */
        data class Line(
            val productId: Uuid,
            val quantity: Int,
            val unitPrice: Money,
            val lineTotal: Money
        )
    }

    /**
     * An order that a shopper placed.
     *
     * @property cartId the cart it was bought from
     * @property placedAt when it was placed
     * @property captureId the payment that took the money, which a refund goes back through
     * @property lines what was bought
     * @property total what the shopper paid
     * @property returns the items that have come back since, in the order they were started
     */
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
     * Stock held for a holder, across products.
     *
     * @property holder whatever the caller chose, such as a cart's ID
     * @property requestedAt when it was asked for
     * @property expiresAt when its holds run out
     * @property lines what it holds
     * @property status HOLDING, ACTIVE, PINNED, COMMITTED or RELEASED
     * @property releaseReason REQUESTED or EXPIRED when it was released, or null otherwise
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

/**
 * Maps an entity's version for the admin's log of it.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [EntityVersion]
 */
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

/** A product's version, with its text in the first of [languages] it has */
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

/** An attribute's version, named in the first of [languages] it has */
private fun DomainAttribute.toEntityVersion(languages: List<Locale.LanguageRange>): EntityVersion =
    EntityVersion.Attribute(
        id = id.value,
        version,
        createdAt,
        name = names.nameFor(languages),
        names = names.byLocale.entries.associate { (locale, name) -> locale.toLanguageTag() to name }
    )

/** A family's version, with its text in the first of [languages] it has */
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

/** A showcase's version */
private fun DomainShowcase.toEntityVersion(): EntityVersion =
    EntityVersion.Showcase(
        id = id.value,
        version,
        createdAt,
        name = name.value,
        products = products.map { it.value }
    )

/** A cart's version */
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

/** A checkout's version */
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

/** An order's version, with its products named in the first of [languages] each has */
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

/** A reservation's version */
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
