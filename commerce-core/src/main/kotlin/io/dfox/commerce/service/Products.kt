package io.dfox.commerce.service

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.Page
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage

/** Every one of the products, or the IDs of all of those that are missing */
internal suspend fun ProductRepository.findEvery(ids: Set<ProductId>): Result<Map<ProductId, Product>, Set<ProductId>> {
    val products = findByIds(ids)
    val missing = ids - products.keys
    return if (missing.isEmpty()) Ok(products) else Err(missing)
}

/**
 * A page of the products that [query] and [filter] match, in the search's order, as [productRepository] has
 * them now. One the search found that the catalog doesn't have is left out. Products are never
 * deleted, so that can only happen when the search outlived its topic, such as an index kept while
 * the topics were reset, and showing the rest beats failing the whole list.
 */
internal suspend fun ProductSearch.findPage(
    productRepository: ProductRepository,
    query: ProductQuery,
    filter: ProductFilter,
    language: SortLanguage,
    after: ProductCursor?
): Page<Product, ProductCursor> {
    val found = search(
        query,
        filter,
        language,
        after,
        size = Page.SIZE
    )
    val products = productRepository.findByIds(found.items.toSet())
    return Page(found.items.mapNotNull { products[it] }, found.next)
}
