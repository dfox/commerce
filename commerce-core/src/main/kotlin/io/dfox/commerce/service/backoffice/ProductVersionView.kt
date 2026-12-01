package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductChange
import kotlin.time.Instant

/**
 * A product as it was at one version, for its history.
 *
 * @property product the product at that version
 * @property changedAt when the version was saved
 * @property changes what's different from the version before, which is empty for the first
 * version, and for a save that changed nothing
 */
data class ProductVersionView(
    val product: Product,
    val changedAt: Instant,
    val changes: List<ProductChange>
)
