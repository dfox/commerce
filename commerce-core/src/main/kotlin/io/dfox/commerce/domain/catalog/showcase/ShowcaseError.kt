package io.dfox.commerce.domain.catalog.showcase

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId

/** Why a showcase refused a change */
sealed interface ShowcaseError : DomainError

/** Why a [ShowcaseRepository] couldn't save a showcase's event */
sealed interface ShowcaseRepositoryError : ShowcaseError

/**
 * A new showcase's ID was already taken.
 *
 * @property showcaseId the ID
 */
data class ShowcaseAlreadyExists(val showcaseId: ShowcaseId): ShowcaseRepositoryError

/**
 * An event was for a showcase that doesn't exist.
 *
 * @property showcaseId the showcase's ID
 */
data class ShowcaseNotFound(val showcaseId: ShowcaseId): ShowcaseRepositoryError

/**
 * Another showcase already has the name.
 *
 * @property name the name
 */
data class DuplicateShowcaseName(val name: ShowcaseName): ShowcaseRepositoryError

/**
 * Another change to the showcase was saved first, so the event doesn't follow on from it.
 *
 * @property showcaseId the showcase's ID
 * @property currentVersion the version the showcase is at now
 * @property sequenceNumber the event's sequence number, which doesn't follow [currentVersion]
 */
data class ShowcaseVersionConflict(
    val showcaseId: ShowcaseId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ShowcaseRepositoryError

/**
 * The showcase shows the product already, and can only show it once.
 *
 * @property showcaseId the showcase's ID
 * @property productId the product
 */
data class ProductAlreadyShown(val showcaseId: ShowcaseId, val productId: ProductId): ShowcaseError

/**
 * The showcase can't show any more products.
 *
 * @property showcaseId the showcase's ID
 * @property maxProducts the most it can show
 */
data class ShowcaseFull(val showcaseId: ShowcaseId, val maxProducts: Int): ShowcaseError

/**
 * The showcase doesn't show the product.
 *
 * @property showcaseId the showcase's ID
 * @property productId the product
 */
data class ProductNotShown(val showcaseId: ShowcaseId, val productId: ProductId): ShowcaseError

/**
 * A new order must hold each of the showcase's products once, and nothing else.
 *
 * @property showcaseId the showcase's ID
 * @property products the products it shows
 * @property requested the order asked for, which didn't hold each of them once
 */
data class ShowcaseOrderMismatch(
    val showcaseId: ShowcaseId,
    val products: List<ProductId>,
    val requested: List<ProductId>
): ShowcaseError
