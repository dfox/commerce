package io.dfox.commerce.infrastructure.catalog.search

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.ServiceError

/**
 * The search refused to write products, since it had them as they are in a later version of the
 * product or its family. This node's copy of the one the event didn't change was a moment behind
 * another node's, which wrote last. The event is tried again a moment later, once the copy has
 * caught up, so the search ends up with both changes.
 *
 * @property productIds the products it refused
 */
data class SearchWriteBehind(val productIds: Set<ProductId>) : ServiceError
