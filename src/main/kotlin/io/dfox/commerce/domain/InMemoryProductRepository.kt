package io.dfox.commerce.domain

import kotlin.uuid.Uuid

class InMemoryProductRepository(
    val products: Map<Uuid, Product>
) : ProductRepository {
    override fun findById(id: Uuid): Product? = products[id]
}