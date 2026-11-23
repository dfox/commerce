package io.dfox.commerce.domain.catalog.showcase

import io.dfox.commerce.domain.DomainEvent
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant

/** A change to one showcase. A showcase's sequence numbers start at 0, with [ShowcaseCreated]. */
sealed interface ShowcaseEvent : DomainEvent {
    val showcaseId: ShowcaseId
    val sequenceNumber: Int
    val createdAt: Instant
}

/** A showcase starts with [products], in the order they show, which can be none */
@ConsistentCopyVisibility
data class ShowcaseCreated private constructor(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val name: ShowcaseName,
    val products: List<ProductId>
): ShowcaseEvent {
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

/** [productId] shows after the showcase's other products */
data class ShowcaseProductAdded(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): ShowcaseEvent

data class ShowcaseProductRemoved(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val productId: ProductId
): ShowcaseEvent

/** Holds every product the showcase has, in their new order */
data class ShowcaseProductsReordered(
    override val showcaseId: ShowcaseId,
    override val sequenceNumber: Int,
    override val createdAt: Instant,
    val products: List<ProductId>
): ShowcaseEvent
