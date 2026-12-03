package io.dfox.commerce.infrastructure.messaging.kafka.inventory

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.domain.inventory.RestockRepositoryError
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates

/**
 * Each finished restock, saved through Kafka Streams to inventory's topic, which is publishing it.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsRestockRepository(private val aggregates: StreamsAggregates) : RestockRepository {

    private val spec = RestockSpec.spec

    /** Reads the restock from this node's copy */
    override suspend fun findRestock(restockId: RestockId): StockRestocked? =
        when (val restocked = aggregates.find(spec, restockId.toString())) {
            is StockRestocked -> restocked
            null -> null
        }

    /** Proposes the restock as a command, which is refused if it's saved already */
    override suspend fun save(restocked: StockRestocked): Result<Unit, RestockRepositoryError> =
        when (val reply = aggregates.propose(spec, restocked)) {
            CommandReply.Accepted -> Ok(Unit)
            // A removed one's ID was used, just as one that exists
            CommandReply.AlreadyExists, CommandReply.Removed -> Err(StockAlreadyReturned(restocked.restockId))
            // A restock is only ever created, and claims nothing else
            CommandReply.NotFound, is CommandReply.Conflict, is CommandReply.Duplicate, is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered ->
                throw IllegalStateException("A restock is only created, but got $reply")
            is CommandReply.Refused -> throw IllegalStateException("A restock refused its own event: ${reply.reason}")
        }
}
