package io.dfox.commerce

import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.domain.catalog.published.ProductId

/** The ID the catalog gave the seeded product with [sku], which every node can find */
suspend fun Dependencies.seededProductId(sku: String): ProductId =
    adminService.findProducts(SortLanguage.ENGLISH).items.single { it.product.sku.value == sku }.product.id
