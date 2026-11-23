package io.dfox.commerce.domain.catalog.showcase

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.catalog.published.ProductId

sealed interface ShowcaseError : DomainError
sealed interface ShowcaseRepositoryError : ShowcaseError

data class ShowcaseAlreadyExists(val showcaseId: ShowcaseId): ShowcaseRepositoryError

data class ShowcaseNotFound(val showcaseId: ShowcaseId): ShowcaseRepositoryError

data class DuplicateShowcaseName(val name: ShowcaseName): ShowcaseRepositoryError

/** Another change was saved first, so the showcase is at [currentVersion], which an event numbered [sequenceNumber] doesn't follow */
data class ShowcaseVersionConflict(
    val showcaseId: ShowcaseId,
    val currentVersion: Int,
    val sequenceNumber: Int
): ShowcaseRepositoryError

data class ProductAlreadyShown(val showcaseId: ShowcaseId, val productId: ProductId): ShowcaseError

data class ShowcaseFull(val showcaseId: ShowcaseId, val maxProducts: Int): ShowcaseError

data class ProductNotShown(val showcaseId: ShowcaseId, val productId: ProductId): ShowcaseError

/** A new order must hold each of the showcase's [products] once, and nothing else, as [requested] didn't */
data class ShowcaseOrderMismatch(
    val showcaseId: ShowcaseId,
    val products: List<ProductId>,
    val requested: List<ProductId>
): ShowcaseError
