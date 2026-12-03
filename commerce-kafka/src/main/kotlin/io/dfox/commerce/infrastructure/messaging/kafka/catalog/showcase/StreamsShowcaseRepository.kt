package io.dfox.commerce.infrastructure.messaging.kafka.catalog.showcase

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.catalog.showcase.DuplicateShowcaseName
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseAlreadyExists
import io.dfox.commerce.domain.catalog.showcase.ShowcaseCreated
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseNotFound
import io.dfox.commerce.domain.catalog.showcase.ShowcaseRepository
import io.dfox.commerce.domain.catalog.showcase.ShowcaseRepositoryError
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates

/**
 * Showcases saved through Kafka Streams: a save is a command, which the task that owns the
 * showcase's partition checks and saves, and reads come from this node's copy of every showcase.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsShowcaseRepository(private val aggregates: StreamsAggregates) : ShowcaseRepository {

    private val spec = ShowcaseSpec.spec

    /** Makes an ID in the name's partition, so the task that checks the name is the one that saves the showcase */
    override fun newId(name: ShowcaseName): ShowcaseId = aggregates.idWith(name.value, ShowcaseId::random)

    /** Reads the showcase from this node's copy */
    override suspend fun findById(id: ShowcaseId): Showcase? = aggregates.find(spec, id.toString())

    /** Reads the showcase that the name's place names, from this node's copy */
    override suspend fun findByName(name: ShowcaseName): Showcase? = aggregates.findAt(spec, ShowcaseSpec.placeOf(name))

    /**
     * Proposes the event as a command, which the task that owns the showcase's partition checks and
     * saves, along with a new showcase's name being unique.
     */
    override suspend fun save(event: ShowcaseEvent): Result<Unit, ShowcaseRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(ShowcaseAlreadyExists(event.showcaseId))
            CommandReply.NotFound -> Err(ShowcaseNotFound(event.showcaseId))
            is CommandReply.Conflict -> Err(ShowcaseVersionConflict(event.showcaseId, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate ->
                (event as? ShowcaseCreated)?.let { created -> Err(DuplicateShowcaseName(created.name)) }
                    ?: throw IllegalStateException("Only a new showcase claims a name, but ${reply.key} was taken by a change")
            is CommandReply.Refused -> throw IllegalStateException("A showcase refused its own event: ${reply.reason}")
            // Only other kinds of save get these
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A showcase is saved as events it proposes, but got $reply")
        }
}
