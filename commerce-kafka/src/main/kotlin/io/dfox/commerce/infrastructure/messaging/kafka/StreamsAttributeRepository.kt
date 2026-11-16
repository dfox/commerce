package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeCursor
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.attribute.AttributeRepositoryError
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict

/**
 * Attributes saved through Kafka Streams: a save is a command, which the task that owns the
 * attribute's partition checks and saves, and reads come from this node's copy of every attribute
 */
internal class StreamsAttributeRepository(private val aggregates: StreamsAggregates) : AttributeRepository {

    private val spec = AttributeSpec.spec

    override suspend fun findById(id: AttributeId): Attribute? = aggregates.find(spec, id.toString())

    override suspend fun findByIds(ids: Set<AttributeId>): Map<AttributeId, Attribute> =
        ids.mapNotNull { id -> aggregates.find(spec, id.toString()) }.associateBy { it.id }

    override suspend fun findPage(after: AttributeCursor?, size: Int): Page<Attribute, AttributeCursor> {
        // Just past the cursor's place, since a range includes both ends
        val from = after?.let { cursor ->
            StateKeys.indexOf(StateKeys.soonestFirst(AttributeSpec.OLDEST_FIRST, cursor.createdAt, cursor.attributeId.toString())) + "\u0000"
        } ?: StateKeys.firstOf(AttributeSpec.OLDEST_FIRST)
        val attributes = aggregates.findBetween(spec, from, StateKeys.lastOf(AttributeSpec.OLDEST_FIRST), size + 1)
        return Page.of(attributes.asSequence(), size, AttributeCursor::of)
    }

    override suspend fun save(event: AttributeEvent): Result<Unit, AttributeRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            CommandReply.AlreadyExists -> Err(AttributeAlreadyExists(event.attributeId))
            CommandReply.NotFound -> Err(AttributeNotFound(event.attributeId))
            is CommandReply.Conflict -> Err(AttributeVersionConflict(event.attributeId, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate -> throw IllegalStateException("An attribute claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("An attribute refused its own event: ${reply.reason}")
            // Only a save that runs a command, or whose spec refuses events, gets these
            is CommandReply.Rejected, is CommandReply.Handled -> throw IllegalStateException("An attribute is saved as events it proposes, but got $reply")
        }
}
