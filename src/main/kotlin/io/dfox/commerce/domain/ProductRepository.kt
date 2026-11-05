package io.dfox.commerce.domain

import kotlin.uuid.Uuid

interface ProductRepository {
    fun findAll(): List<Product>
    fun findById(id: Uuid): Product?
    fun findByIds(ids: Set<Uuid>): Map<Uuid, Product>
    fun save(product: Product)
}