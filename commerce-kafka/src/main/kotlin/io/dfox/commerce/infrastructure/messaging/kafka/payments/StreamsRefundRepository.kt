package io.dfox.commerce.infrastructure.messaging.kafka.payments

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.domain.payments.RefundRepositoryError
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates

/**
 * Each refund's outcome, saved through Kafka Streams to payments' topic, which is publishing it.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsRefundRepository(private val aggregates: StreamsAggregates) : RefundRepository {

    private val spec = RefundSpec.spec

    /** Reads the outcome from this node's copy */
    override suspend fun findByReference(reference: String): PaymentsIntegrationEvent? = aggregates.find(spec, reference)

    /** Proposes the outcome as a command, which is refused if one for the reference is saved already */
    override suspend fun save(event: PaymentsIntegrationEvent): Result<Unit, RefundRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(RefundAlreadyRecorded(event.reference))
            // An outcome is only ever created, and claims nothing else
            CommandReply.NotFound, is CommandReply.Conflict, is CommandReply.Duplicate, is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered ->
                throw IllegalStateException("A refund's outcome is only created, but got $reply")
            is CommandReply.Refused -> throw IllegalStateException("A refund's outcome refused its own event: ${reply.reason}")
        }
}
