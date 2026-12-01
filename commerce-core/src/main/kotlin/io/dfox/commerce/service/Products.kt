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

/**
 * Finds several products, every one of which must exist.
 *
 * @param ids the products' IDs
 * @return every one of the products, by ID, or the IDs of all of those that are missing
 */
internal suspend fun ProductRepository.findEvery(ids: Set<ProductId>): Result<Map<ProductId, Product>, Set<ProductId>> {
    val products = findByIds(ids)
    val missing = ids - products.keys
    return if (missing.isEmpty()) Ok(products) else Err(missing)
}

/**
 * Finds a page of the products a search matches, in the search's order, as the catalog has them
 * now. One the search found that the catalog doesn't have is left out. Products are never deleted,
 * so that can only happen when the search outlived its topic, such as an index kept while the
 * topics were reset, and showing the rest beats failing the whole list.
 *
 * @param productRepository the catalog, which the products are loaded from
 * @param query what was typed
 * @param filter the attribute values picked
 * @param language the language whose names the list is in order of
 * @param after the place to start after, or null to start with the first
 * @return a page of the products, with where the next page starts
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
