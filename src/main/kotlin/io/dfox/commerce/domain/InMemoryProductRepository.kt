package io.dfox.commerce.domain

import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

class InMemoryProductRepository : ProductRepository {

    val products = ConcurrentHashMap<Uuid, Product>()

    override fun findAll(): List<Product> = products.values.sortedBy { it.name }
    override fun findById(id: Uuid): Product? = products[id]
    override fun findByIds(ids: Set<Uuid>): Map<Uuid, Product> =
        ids.fold(mutableMapOf<Uuid, Product>()) { acc, id ->
            val product = findById(id)
            if (product != null) {
                acc[id] = product
            }
            acc
        }.toMap()

    override fun save(product: Product) {
        products[product.id] = product
    }
}