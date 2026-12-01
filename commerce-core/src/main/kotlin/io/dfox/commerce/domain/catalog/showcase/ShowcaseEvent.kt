package io.dfox.commerce.domain.catalog.showcase

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant

/** Something that happened to a showcase */
sealed interface ShowcaseEvent : DomainEvent {
    /** The showcase it happened to */
    val showcaseId: ShowcaseId

    /** Where it comes in the showcase's events, starting at 0 for its creation */
    val sequenceNumber: Int

    /** When it happened */
    val createdAt: Instant
}

/**
 * A showcase was made.
 *
 * @property name what it's found by
 * @property products the products it starts with, in the order they show, which can be none
 */
@ConsistentCopyVisibility
data class ShowcaseCreated private constructor(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val name: ShowcaseName,
    val products: List<ProductId>
): ShowcaseEvent {
    /**
     * Makes the event, which is always a showcase's first.
     *
     * @param showcaseId the new showcase's ID
     * @param createdAt when it was made
     * @param name what it's found by
     * @param products the products it starts with, in order
     */
    constructor(
        showcaseId: ShowcaseId,
        createdAt: Instant,
        name: ShowcaseName,
        products: List<ProductId>
    ): this(
        showcaseId,
        sequenceNumber = 0,
        createdAt,
        name,
        products
    )
}

/**
 * A product shows after the showcase's other products.
 *
 * @property productId the product
 */
data class ShowcaseProductAdded(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): ShowcaseEvent

/**
 * A product no longer shows.
 *
 * @property productId the product
 */
data class ShowcaseProductRemoved(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): ShowcaseEvent

/**
 * The showcase's products were put in a new order.
 *
 * @property products every product it shows, in their new order
 */
data class ShowcaseProductsReordered(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val products: List<ProductId>
): ShowcaseEvent
