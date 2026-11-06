package io.dfox.commerce.domain

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.onOk
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import java.util.concurrent.ConcurrentHashMap
import kotlin.uuid.Uuid

class InMemoryProductRepository : ProductRepository {

    private class Stored(val product: Product, val events: List<ProductEvent>)

    private val storedById = ConcurrentHashMap<Uuid, Stored>()
    private val idsBySku = ConcurrentHashMap<String, Uuid>()

    // Dropping the oldest events means tryEmit never fails, and a slow subscriber
    // misses events rather than holding up a save
    private val _events = MutableSharedFlow<ProductEvent>(
        replay = ProductRepository.EVENT_REPLAY_SIZE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )

    override val events: SharedFlow<ProductEvent> = _events.asSharedFlow()

    override suspend fun findAll(): List<Product> =
        storedById.values.map { it.product }.sortedBy { it.name }

    override suspend fun findById(id: Uuid): Product? = storedById[id]?.product

    override suspend fun findByIds(ids: Set<Uuid>): Map<Uuid, Product> =
        ids.fold(mutableMapOf<Uuid, Product>()) { acc, id ->
            val product = findById(id)
            if (product != null) {
                acc[id] = product
            }
            acc
        }.toMap()

    override suspend fun findEvents(productId: Uuid, fromSequenceNumber: Int): List<ProductEvent> =
        storedById[productId]?.events?.drop(fromSequenceNumber).orEmpty()

    override suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError> {
        var result: Result<Unit, ProductRepositoryError> = Ok(Unit)

        storedById.compute(event.productId) { id, stored ->
            when {
                event is ProductCreated && stored != null -> {
                    result = Err(ProductAlreadyExists(id))
                    stored
                }
                event is ProductCreated -> {
                    // Apply first because this is what rejects an invalid event, which must not
                    // leave its SKU claimed
                    val product = Product.applyCreate(event)
                    if (idsBySku.putIfAbsent(event.sku, id) == null) {
                        Stored(product, listOf(event))
                    }
                    else {
                        result = Err(DuplicateSku(event.sku))
                        null
                    }
                }
                stored == null -> {
                    result = Err(ProductNotFound(id))
                    null
                }
                stored.product.version != event.sequenceNumber - 1 -> {
                    result = Err(
                        ProductVersionConflict(id, stored.product.version, event.sequenceNumber)
                    )
                    stored
                }
                else -> Stored(stored.product.applyEvent(event), stored.events + event)
            }
        }

        // Emit outside compute so that subscribers never run while holding the map's lock
        return result.onOk {
            _events.tryEmit(event)
        }
    }
}
