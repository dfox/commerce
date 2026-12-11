package io.dfox.commerce.infrastructure.messaging.kafka.catalog.product

import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.infrastructure.avro.ProductAvro
import io.dfox.commerce.infrastructure.avro.StoredProductAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec

/**
 * Products as commands. Each SKU is unique, which the task that owns its partition checks, since
 * a product's ID is made to go to its SKU's partition. Every version and event is kept, since a
 * cart shows each product as it was when it was added, and the admin reads a product's history.
 */
internal object ProductSpec {
    /**
     * Finds a SKU's place in the list of SKUs, which is also the unique key it claims.
     *
     * @param sku the SKU
     * @return its place
     */
    fun placeOf(sku: Sku): String = "sku/${sku.value}"

    /** How products are saved */
    val spec = AggregateSpec<ProductEvent, Product>(
        name = TopicSpecs.products.name,
        events = ProductAvro,
        state = StoredProductAvro,
        keyOf = { event -> event.productId.toString() },
        sequenceNumberOf = ProductEvent::sequenceNumber,
        creates = { event -> event is ProductCreated },
        versionOf = Product::version,
        apply = { current, event ->
            if (event is ProductCreated) {
                Product.applyCreate(event)
            }
            else {
                checkNotNull(current) { "${event.productId} was changed before it was created" }.applyEvent(event)
            }
        },
        indexesOf = { product -> listOf(placeOf(product.sku)) },
        uniqueKeysOf = { event -> if (event is ProductCreated) listOf(placeOf(event.sku)) else emptyList() },
        keepsHistory = true
    )
}
