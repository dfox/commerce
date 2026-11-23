package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant

/**
 * Products the shop wants shoppers to see, in the order they show, such as on its home page. It's
 * one aggregate, rather than a flag on each product, so that the order and the limit of
 * [MAX_PRODUCTS] are its own rules. Products are never deleted, so every product it names exists.
 * [version] is the sequence number of its latest event.
 */
@ConsistentCopyVisibility
data class Showcase private constructor(
    val id: ShowcaseId,
    val version: Int,
    val createdAt: Instant,
    val name: ShowcaseName,
    val products: List<ProductId>
) {
    init {
        if (products.size > MAX_PRODUCTS || products.toSet().size != products.size) {
            throw IllegalArgumentException("Invalid products: $products")
        }
    }

    companion object {
        const val MAX_PRODUCTS = 8

        /**
         * A showcase that starts with [products], in that order, as long as it holds each once and
         * no more than [MAX_PRODUCTS]. Starting with them, rather than adding them after, means a
         * seed that stops part way can't leave a showcase holding only some of them.
         */
        fun create(
            id: ShowcaseId,
            name: ShowcaseName,
            products: List<ProductId>,
            createdAt: Instant
        ): Result<ShowcaseCreated, ShowcaseError> {
            val repeated = products.groupingBy { it }.eachCount().filterValues { it > 1 }.keys.firstOrNull()
            return when {
                repeated != null -> Err(ProductAlreadyShown(id, repeated))
                products.size > MAX_PRODUCTS -> Err(ShowcaseFull(id, MAX_PRODUCTS))
                else -> Ok(ShowcaseCreated(showcaseId = id, createdAt, name, products))
            }
        }

        fun applyCreate(event: ShowcaseCreated): Showcase =
            Showcase(
                id = event.showcaseId,
                version = 0,
                createdAt = event.createdAt,
                name = event.name,
                products = event.products
            )

        /**
         * The showcase as [events] leave it, which is how a past version is loaded. Null if there
         * are no events.
         *
         * @throws IllegalStateException if the events don't start with [ShowcaseCreated] and follow on
         */
        fun replay(events: List<ShowcaseEvent>): Showcase? {
            val first = events.firstOrNull() ?: return null
            if (first !is ShowcaseCreated) {
                throw IllegalStateException("History doesn't start with ShowcaseCreated: ${first.showcaseId}")
            }
            return events.drop(1).fold(applyCreate(first), Showcase::applyEvent)
        }

        /**
         * A showcase a store kept, from the properties of one it saved. Only stores may call this
         * (enforced by SourceRulesTest), since everything else changes a showcase through its events.
         */
        fun restore(
            id: ShowcaseId,
            version: Int,
            createdAt: Instant,
            name: ShowcaseName,
            products: List<ProductId>
        ): Showcase {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return Showcase(
                id,
                version,
                createdAt,
                name,
                products
            )
        }
    }

    /** Shows [productId] after the showcase's other products, unless it shows it already or has [MAX_PRODUCTS] */
    fun addProduct(productId: ProductId, addedAt: Instant): Result<ShowcaseProductAdded, ShowcaseError> =
        when {
            productId in products -> Err(ProductAlreadyShown(id, productId))
            products.size >= MAX_PRODUCTS -> Err(ShowcaseFull(id, MAX_PRODUCTS))
            else -> Ok(ShowcaseProductAdded(id, sequenceNumber = version + 1, createdAt = addedAt, productId))
        }

    fun removeProduct(productId: ProductId, removedAt: Instant): Result<ShowcaseProductRemoved, ShowcaseError> =
        if (productId in products) {
            Ok(ShowcaseProductRemoved(id, sequenceNumber = version + 1, createdAt = removedAt, productId))
        }
        else {
            Err(ProductNotShown(id, productId))
        }

    /**
     * Shows the showcase's products in the order of [order], which must hold each of them once, or
     * gives no event, as null, if that's the order they're in already
     */
    fun reorder(order: List<ProductId>, reorderedAt: Instant): Result<ShowcaseProductsReordered?, ShowcaseError> =
        when {
            order.size != products.size || order.toSet() != products.toSet() -> Err(ShowcaseOrderMismatch(id, products, order))
            order == products -> Ok(null)
            else -> Ok(ShowcaseProductsReordered(id, sequenceNumber = version + 1, createdAt = reorderedAt, order))
        }

    fun applyEvent(event: ShowcaseEvent): Showcase =
        if (event.showcaseId != id) {
            throw IllegalStateException(
                "Event belongs to another showcase: " +
                "Showcase: $id, " +
                "Event showcase: ${event.showcaseId}"
            )
        }
        else if (event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        else {
            when (event) {
                is ShowcaseProductAdded -> copy(version = version + 1, products = products + event.productId)
                is ShowcaseProductRemoved -> copy(version = version + 1, products = products - event.productId)
                is ShowcaseProductsReordered -> copy(version = version + 1, products = event.products)
                is ShowcaseCreated ->
                    throw IllegalStateException("Cannot apply ShowcaseCreated to existing showcase")
            }
        }
}
