package io.dfox.commerce.infrastructure.catalog.search

import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.service.ServiceError

/**
 * The family's copy didn't have what the search needs to index its products yet, as
 * [ProductCopyBehind] says of a product. The event is tried again a moment later.
 *
 * @property familyId the family
 */
data class ProductFamilyCopyBehind(val familyId: ProductFamilyId) : ServiceError
