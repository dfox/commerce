package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductChange
import kotlin.time.Instant

/**
 * [product] as it was at one version, which [changedAt] is when it was saved. [changes] are what's
 * different from the version before, which is empty for the first version, and for a save that
 * changed nothing.
 */
data class ProductVersionView(
    val product: Product,
    val changedAt: Instant,
    val changes: List<ProductChange>
)
