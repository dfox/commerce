package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant

/**
 * Products the shop puts in front of shoppers, in order, such as on its home page. It's one
 * aggregate, rather than a flag on each product, so that the order and the limit of [MAX_PRODUCTS]
 * are its own rules.
 *
 * @property id the showcase's ID
 * @property version the sequence number of its latest event
 * @property createdAt when it was made
 * @property name what it's found by, such as `home`
 * @property products the products it shows, in order. Products are never deleted, so every one it
 * names exists.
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

    /** Makes showcases, from their events or from what a store kept */
    companion object {
        /** The most products a showcase can show */
        const val MAX_PRODUCTS = 8

        /**
         * Makes a showcase that starts with some products. Starting with them, rather than adding
         * them after, means a seed that stops part way can't leave a showcase holding only some of
         * them.
         *
         * @param id the showcase's ID
         * @param name what it's found by
         * @param products the products it shows, in order, each once and no more than
         * [MAX_PRODUCTS]
         * @param createdAt when it was made
         * @return the event that makes it, or [ProductAlreadyShown] or [ShowcaseFull]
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

        /**
         * Turns a showcase's creation into the showcase.
         *
         * @param event the showcase's creation
         * @return the showcase it makes
         */
        fun applyCreate(event: ShowcaseCreated): Showcase =
            Showcase(
                id = event.showcaseId,
                version = 0,
                createdAt = event.createdAt,
                name = event.name,
                products = event.products
            )

        /**
         * Rebuilds a showcase from its events, which is how a past version is loaded.
         *
         * @param events the showcase's events, from its creation, in order
         * @return the showcase as [events] leave it, or null if there are none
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
         * Rebuilds a showcase that a store kept, from the properties of the one it saved. Only
         * stores may call this (enforced by SourceRulesTest), since everything else changes a
         * showcase through its events.
         *
         * @param id the showcase's ID
         * @param version the sequence number of its latest event
         * @param createdAt when it was made
         * @param name what it's found by
         * @param products the products it shows, in order
         * @return the showcase
         * @throws IllegalArgumentException if what was kept isn't a valid showcase, which only
         * corrupted state could cause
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

    /**
     * Shows a product after the showcase's other products.
     *
     * @param productId the product
     * @param addedAt when it was added
     * @return [ShowcaseProductAdded], or [ProductAlreadyShown] or [ShowcaseFull]
     */
    fun addProduct(productId: ProductId, addedAt: Instant): Result<ShowcaseProductAdded, ShowcaseError> =
        when {
            productId in products -> Err(ProductAlreadyShown(id, productId))
            products.size >= MAX_PRODUCTS -> Err(ShowcaseFull(id, MAX_PRODUCTS))
            else -> Ok(ShowcaseProductAdded(id, sequenceNumber = version + 1, createdAt = addedAt, productId))
        }

    /**
     * Stops showing a product.
     *
     * @param productId the product
     * @param removedAt when it was removed
     * @return [ShowcaseProductRemoved], or [ProductNotShown]
     */
    fun removeProduct(productId: ProductId, removedAt: Instant): Result<ShowcaseProductRemoved, ShowcaseError> =
        if (productId in products) {
            Ok(ShowcaseProductRemoved(id, sequenceNumber = version + 1, createdAt = removedAt, productId))
        }
        else {
            Err(ProductNotShown(id, productId))
        }

    /**
     * Puts the showcase's products in a new order.
     *
     * @param order the products in their new order, which must hold each of them once
     * @param reorderedAt when they were reordered
     * @return [ShowcaseProductsReordered], or null if that's the order they're in already, or
     * [ShowcaseOrderMismatch]
     */
    fun reorder(order: List<ProductId>, reorderedAt: Instant): Result<ShowcaseProductsReordered?, ShowcaseError> =
        when {
            order.size != products.size || order.toSet() != products.toSet() -> Err(ShowcaseOrderMismatch(id, products, order))
            order == products -> Ok(null)
            else -> Ok(ShowcaseProductsReordered(id, sequenceNumber = version + 1, createdAt = reorderedAt, order))
        }

    /**
     * Applies one of the showcase's events, which is how it changes, both live and when its events
     * are replayed.
     *
     * @param event the event, which must be the showcase's next
     * @return the showcase after the event
     * @throws IllegalStateException if the event is another showcase's, or isn't the next
     */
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
