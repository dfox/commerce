package io.dfox.commerce.infrastructure.catalog.search

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.ServiceError

/**
 * The product's copy didn't have the event at [sequenceNumber] yet when the search went to index
 * it, as a reader can now and then be a moment behind what the broker confirmed. The event is tried
 * again a moment later.
 */
data class ProductCopyBehind(val productId: ProductId, val sequenceNumber: Int) : ServiceError
