package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.catalog.published.ProductId

/** One of a family's products, with the values that set it apart from the others */
data class FamilyProduct(val productId: ProductId, val values: VariantValues)
