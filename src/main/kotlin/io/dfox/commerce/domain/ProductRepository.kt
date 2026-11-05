package io.dfox.commerce.domain

import kotlin.uuid.Uuid

interface ProductRepository {
    suspend fun findAll(): List<Product>
    suspend fun findById(id: Uuid): Product?
    suspend fun findByIds(ids: Set<Uuid>): Map<Uuid, Product>
    suspend fun save(product: Product)
}