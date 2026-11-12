package io.dfox.commerce.infrastructure.catalog.product

import io.dfox.commerce.infrastructure.avro.ProductAvro
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.*
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.StripedLocks
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Products saved as their events in the products topic, with each product's current state and
 * events kept in the store, each event under its own key. The products are indexed by SKU, so a
 * page is read from its starting SKU rather than by sorting every product.
 *
 * A SKU must be unique across products, which no one product's lock can promise, so a new product
 * also takes its SKU's lock, from a set of its own, while it checks the index and is saved. With
 * one writer, that's enough.
 */
class EventSourcedProductRepository(
    products: AggregateLog<ProductEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.products)),
    store: Store = InMemoryStore()
) : EventSourcedRepository<ProductId, ProductEvent>(products, store, ProductEvent::productId), ProductRepository {

    private val skuLocks = StripedLocks()

    override suspend fun findPage(after: Sku?, size: Int): Page<Product, Sku> =
        read {
            // Every member for a SKU sorts before the SKU followed by anything above the separator
            val members = store.findMembers(BY_SKU, after?.let { "${it.value}$AFTER_SEPARATOR" }, size + 1)
            Page.of(findAll(members.map { IndexMembers.idOf(it).toString() }).asSequence(), size) { it.sku }
        }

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

    // A product's sequence numbers start at 0, so version n is its first n + 1 events
    override suspend fun findVersion(id: ProductId, version: Int): Product? =
        read(id) {
            val current = store.find(PRODUCTS, id.toString())
            if (current == null || version !in 0..current.version) {
                null
            }
            else {
                Product.replay(findEvents(id, 0..version))
            }
        }

    override suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<ProductEvent> =
        read(productId) {
            val current = store.find(PRODUCTS, productId.toString())
            if (current == null) emptyList() else findEvents(productId, fromSequenceNumber.coerceAtLeast(0)..current.version)
        }

    override fun newId(sku: Sku): ProductId = idWith(sku.value, ProductId::random)

    override suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError> =
        saveAtOwner(event, ProductAvro, ProductRepositoryError::class) { saveHere(event) }

    override val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = super.requests + saveRequest(ProductAvro) { event -> saveHere(event) }

    /** Saves [event] on this node, which owns its stream */
    private suspend fun saveHere(event: ProductEvent): Result<Unit, ProductRepositoryError> =
        withLock(event.productId) {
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
        batch.put(EVENTS, eventKey(event.productId, event.sequenceNumber), event)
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
        const val BY_SKU = "products-by-sku"

        // Below any character a SKU can have, so a SKU's members come before a longer SKU's
        private const val SEPARATOR = '\u0000'
        private const val AFTER_SEPARATOR = '\u0001'

        private fun skuPrefix(sku: Sku) = "${sku.value}$SEPARATOR"

        private fun eventKey(productId: ProductId, sequenceNumber: Int) = "$productId/$sequenceNumber"
    }
}
