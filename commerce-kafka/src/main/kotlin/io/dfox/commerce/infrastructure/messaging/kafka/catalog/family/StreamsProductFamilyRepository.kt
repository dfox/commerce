package io.dfox.commerce.infrastructure.messaging.kafka.catalog.family

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyAlreadyExists
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepositoryError
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates

/**
 * Product families saved through Kafka Streams: a save is a command, which the task that owns the
 * family's partition checks and saves, and reads come from this node's copy of every family.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsProductFamilyRepository(private val aggregates: StreamsAggregates) : ProductFamilyRepository {

    private val spec = ProductFamilySpec.spec

    /** Reads the family from this node's copy */
    override suspend fun findById(id: ProductFamilyId): ProductFamily? = aggregates.find(spec, id.toString())

    /** Reads each family from this node's copy */
    override suspend fun findByIds(ids: Set<ProductFamilyId>): Map<ProductFamilyId, ProductFamily> =
        ids.mapNotNull { id -> aggregates.find(spec, id.toString()) }.associateBy { it.id }

    /** Proposes the event as a command, which the task that owns the family's partition checks and saves */
    override suspend fun save(event: ProductFamilyEvent): Result<Unit, ProductFamilyRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(ProductFamilyAlreadyExists(event.familyId))
            CommandReply.NotFound -> Err(ProductFamilyNotFound(event.familyId))
            is CommandReply.Conflict -> Err(ProductFamilyVersionConflict(event.familyId, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate -> throw IllegalStateException("A family claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("A family refused its own event: ${reply.reason}")
            // Only other kinds of save get these
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A family is saved as events it proposes, but got $reply")
        }
}
