package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.catalog.published.ProductId

/**
 * One of a family's products, with the values that set it apart from the others.
 *
 * @property productId the product
 * @property values its value for each attribute the family's products differ by
 */
data class FamilyProduct(val productId: ProductId, val values: VariantValues)
