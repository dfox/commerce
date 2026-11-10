package io.dfox.commerce.infrastructure.catalog.product

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.*
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.InMemoryLogTransactions
import io.dfox.commerce.infrastructure.messaging.TopicRepository
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ConcurrentSkipListMap

/**
 * Products saved as their events in the products topic, with each product's current state and
 * events held in memory. The products are indexed by SKU in order, as a database index would keep
 * them, so a page is read from its starting SKU rather than by sorting every product.
 *
 * A SKU must be unique across products, which no one product's lock can promise, so a new
 * product claims its SKU in the index before its event is recorded, and gives it back if that
 * fails. With one writer, that's enough.
 */
class TopicProductRepository(
    products: AggregateLog<ProductEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.products), InMemoryLogTransactions)
) : TopicRepository<ProductId, ProductEvent>(products, ProductEvent::productId), ProductRepository {

    private class Stored(val product: Product, val events: List<ProductEvent>)

    private val storedById = ConcurrentHashMap<ProductId, Stored>()
    private val idsBySku = ConcurrentSkipListMap<Sku, ProductId>()

    // A SKU is claimed just before its product is stored, so one that has no product yet is skipped
    override suspend fun findPage(after: Sku?, size: Int): Page<Product, Sku> =
        read {
            val ids = if (after == null) idsBySku.values else idsBySku.tailMap(after, false).values
            Page.of(ids.asSequence().mapNotNull { id -> storedById[id]?.product }, size) { it.sku }
        }

    override suspend fun findById(id: ProductId): Product? = read(id) { storedById[id]?.product }

    override suspend fun findByIds(ids: Set<ProductId>): Map<ProductId, Product> =
        ids.mapNotNull { id -> findById(id)?.let { id to it } }.toMap()

    // A product's sequence numbers start at 0, so version n is its first n + 1 events
    override suspend fun findVersion(id: ProductId, version: Int): Product? =
        read(id) {
            storedById[id]?.events
                ?.takeIf { version in it.indices }
                ?.let { events -> Product.replay(events.take(version + 1)) }
        }

    override suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<ProductEvent> =
        read(productId) { storedById[productId]?.events?.drop(fromSequenceNumber).orEmpty() }

    override suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError> =
        withLock(event.productId) {
            val stored = storedById[event.productId]
            when {
                event is ProductCreated && stored != null -> Err(ProductAlreadyExists(event.productId))
                event is ProductCreated -> create(event)
                stored == null -> Err(ProductNotFound(event.productId))
                stored.product.version != event.sequenceNumber - 1 ->
                    Err(ProductVersionConflict(event.productId, stored.product.version, event.sequenceNumber))
                else -> {
                    record(event)
                    Ok(Unit)
                }
            }
        }

    /** Claims the SKU, then records the product, giving the SKU back if the product isn't recorded */
    private suspend fun create(event: ProductCreated): Result<Unit, ProductRepositoryError> {
        if (idsBySku.putIfAbsent(event.sku, event.productId) != null) {
            return Err(DuplicateSku(event.sku))
        }
        try {
            record(event)
        } catch (e: Exception) {
            // If the topic did take it, reading the product again claims the SKU again
            val _ = idsBySku.remove(event.sku, event.productId)
            throw e
        }
        return Ok(Unit)
    }

    override fun apply(event: ProductEvent) {
        val _ = storedById.compute(event.productId) { _, stored ->
            if (event is ProductCreated) {
                val _ = idsBySku.putIfAbsent(event.sku, event.productId)
                Stored(Product.applyCreate(event), listOf(event))
            }
            else {
                val current = stored ?: throw IllegalStateException("${event.productId} was changed before it was created")
                Stored(current.product.applyEvent(event), current.events + event)
            }
        }
    }

    override fun forget(key: ProductId) {
        storedById.remove(key)?.let { stored -> val _ = idsBySku.remove(stored.product.sku, key) }
    }
}
