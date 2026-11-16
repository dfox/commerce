package io.dfox.commerce.infrastructure.catalog.product

import io.dfox.commerce.infrastructure.avro.ProductAvro
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.*
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.StripedLocks
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Products saved as their events in the products topic, with each product's current state, its
 * events and every version it has had kept in the store, each event and version under its own key.
 * A cart shows each item's product as it was when it was added, so a past version is read on every
 * cart read, and keeping each one makes that a single read, at the cost of a copy of the product
 * for each edit. The products are indexed by SKU, so one
 * is found by its SKU, and a SKU that's taken is found without reading every product. Lists of
 * products come from the product search instead, which orders them by name.
 *
 * A SKU must be unique across products, which no one product's lock can promise, so a new product
 * also takes its SKU's lock, from a set of its own, while it checks the index and is saved. With
 * one writer, that's enough.
 */
class EventSourcedProductRepository(
    products: AggregateLog<ProductEvent>,
    store: Store
) : EventSourcedAggregateRepository<ProductId, ProductEvent, ProductRepositoryError>(
    aggregates = products,
    store,
    keyOf = ProductEvent::productId,
    mapping = ProductAvro,
    family = ProductRepositoryError::class
), ProductRepository {

    private val skuLocks = StripedLocks()

    override suspend fun findById(id: ProductId): Product? = read(id) { store.find(PRODUCTS, id.toString()) }

    // A SKU's one member sorts just after the SKU itself
    override suspend fun findBySku(sku: Sku): Product? =
        read {
            store.findMembers(BY_SKU, sku.value, 1)
                .firstOrNull { it.startsWith(skuPrefix(sku)) }
                ?.let { member -> store.find(PRODUCTS, IndexMembers.idOf(member).toString()) }
        }

    override suspend fun findByIds(ids: Set<ProductId>): Map<ProductId, Product> =
        read { findAll(ids.map { it.toString() }).associateBy { it.id } }

    override suspend fun findVersion(id: ProductId, version: Int): Product? =
        read(id) { store.find(VERSIONS, eventKey(id, version)) ?: replayVersion(id, version) }

    override suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int, toSequenceNumber: Int): List<ProductEvent> =
        read(productId) {
            val current = store.find(PRODUCTS, productId.toString())
            if (current == null) {
                emptyList()
            }
            else {
                findEvents(productId, fromSequenceNumber.coerceAtLeast(0)..minOf(toSequenceNumber, current.version))
            }
        }

    override fun newId(sku: Sku): ProductId = idWith(sku.value, ProductId::random)

    override suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError> =
        saving(event) {
            val product = store.find(PRODUCTS, event.productId.toString())
            when {
                event is ProductCreated && product != null -> Err(ProductAlreadyExists(event.productId))
                event is ProductCreated -> create(event)
                product == null -> Err(ProductNotFound(event.productId))
                product.version != event.sequenceNumber - 1 ->
                    Err(ProductVersionConflict(event.productId, product.version, event.sequenceNumber))
                else -> {
                    record(event)
                    Ok(Unit)
                }
            }
        }

    /** Records the product, unless another already has its SKU */
    private suspend fun create(event: ProductCreated): Result<Unit, ProductRepositoryError> =
        skuLocks.withLock(event.sku) {
            val taken = store.findMembers(BY_SKU, event.sku.value, 1).any { it.startsWith(skuPrefix(event.sku)) }
            if (taken) {
                Err(DuplicateSku(event.sku))
            }
            else {
                record(event)
                Ok(Unit)
            }
        }

    override suspend fun readAhead(events: List<ProductEvent>, batch: StoreBatch) =
        batch.readAhead(PRODUCTS, events.filterNot { it is ProductCreated }.map { it.productId.toString() })

    override suspend fun apply(event: ProductEvent, batch: StoreBatch) {
        val key = event.productId.toString()
        val product = if (event is ProductCreated) {
            batch.index(BY_SKU, skuPrefix(event.sku) + key)
            Product.applyCreate(event)
        }
        else {
            val current = batch.find(PRODUCTS, key)
                ?: throw IllegalStateException("${event.productId} was changed before it was created")
            current.applyEvent(event)
        }
        batch.put(PRODUCTS, key, product)
        batch.put(VERSIONS, eventKey(event.productId, event.sequenceNumber), product)
        batch.put(EVENTS, eventKey(event.productId, event.sequenceNumber), event)
    }

    /**
     * Version [version] of the product, rebuilt from its events, or null if it has no such version.
     * A store written before versions were kept has none for the edits made then.
     */
    private suspend fun replayVersion(id: ProductId, version: Int): Product? {
        val current = store.find(PRODUCTS, id.toString())
        // A product's sequence numbers start at 0, so version n is its first n + 1 events
        return if (current == null || version !in 0..current.version) {
            null
        }
        else {
            Product.replay(findEvents(id, 0..version))
        }
    }

        /** Every product found among [keys], in their order, leaving out any that aren't found */
    private suspend fun findAll(keys: List<String>): List<Product> {
        val found = store.findAll(PRODUCTS, keys)
        return keys.mapNotNull { found[it] }
    }

    private suspend fun findEvents(productId: ProductId, sequenceNumbers: IntRange): List<ProductEvent> {
        val keys = sequenceNumbers.map { eventKey(productId, it) }
        val found = store.findAll(EVENTS, keys)
        return keys.map { key -> found[key] ?: throw IllegalStateException("No event $key, though its product is past it") }
    }

    companion object {
        val PRODUCTS = ValueSpec<Product>("products")
        val EVENTS = ValueSpec<ProductEvent>("product-events")

        /** Each version of each product, under the same key as the event that made it */
        val VERSIONS = ValueSpec<Product>("product-versions")
        const val BY_SKU = "products-by-sku"

        // Below any character a SKU can have, so a SKU's members come before a longer SKU's
        private const val SEPARATOR = '\u0000'

        private fun skuPrefix(sku: Sku) = "${sku.value}$SEPARATOR"

        internal fun eventKey(productId: ProductId, sequenceNumber: Int) = "$productId/$sequenceNumber"
    }
}
