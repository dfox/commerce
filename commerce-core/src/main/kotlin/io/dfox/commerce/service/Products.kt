package io.dfox.commerce.service

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.product.ProductRepository

/** Every one of the products, or the IDs of all of those that are missing */
internal suspend fun ProductRepository.findEvery(ids: Set<ProductId>): Result<Map<ProductId, Product>, Set<ProductId>> {
    val products = findByIds(ids)
    val missing = ids - products.keys
    return if (missing.isEmpty()) Ok(products) else Err(missing)
}
