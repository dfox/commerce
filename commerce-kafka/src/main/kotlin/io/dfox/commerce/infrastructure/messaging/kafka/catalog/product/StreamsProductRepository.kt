package io.dfox.commerce.infrastructure.messaging.kafka.catalog.product

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.ProductRepositoryError
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import kotlinx.coroutines.flow.Flow

/**
 * Products saved through Kafka Streams: a save is a command, which the task that owns the
 * product's partition checks and saves, and reads come from this node's copy of every product,
 * with every version and event each has had.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsProductRepository(private val aggregates: StreamsAggregates) : ProductRepository {

    private val spec = ProductSpec.spec

    /** Makes an ID in the SKU's partition, so the task that checks the SKU is the one that saves the product */
    override fun newId(sku: Sku): ProductId = aggregates.idWith(sku.value, ProductId::random)

    /** Reads the product from this node's copy */
    override suspend fun findById(id: ProductId): Product? = aggregates.find(spec, id.toString())

    /** Reads the product that the SKU's place names, from this node's copy */
    override suspend fun findBySku(sku: Sku): Product? = aggregates.findAt(spec, ProductSpec.placeOf(sku))

    /** Reads each product from this node's copy */
    override suspend fun findByIds(ids: Set<ProductId>): Map<ProductId, Product> =
        ids.mapNotNull { id -> aggregates.find(spec, id.toString()) }.associateBy { it.id }

    /** Reads the version from the history this node's copy keeps */
    override suspend fun findVersion(id: ProductId, version: Int): Product? = aggregates.findVersion(spec, id.toString(), version)

    /** Reads the events from the history this node's copy keeps */
    override suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int, toSequenceNumber: Int): List<ProductEvent> =
        aggregates.findEvents(spec, productId.toString(), fromSequenceNumber.coerceAtLeast(0), toSequenceNumber)

    /**
     * Proposes the event as a command, which the task that owns the product's partition checks and
     * saves, along with a new product's SKU being unique.
     */
    override suspend fun save(event: ProductEvent): Result<Unit, ProductRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(ProductAlreadyExists(event.productId))
            CommandReply.NotFound -> Err(ProductNotFound(event.productId))
            is CommandReply.Conflict -> Err(ProductVersionConflict(event.productId, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate ->
                (event as? ProductCreated)?.let { created -> Err(DuplicateSku(created.sku)) }
                    ?: throw IllegalStateException("Only a new product claims a SKU, but ${reply.key} was taken by a change")
            is CommandReply.Refused -> throw IllegalStateException("A product refused its own event: ${reply.reason}")
            // Only other kinds of save get these
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A product is saved as events it proposes, but got $reply")
        }
}
