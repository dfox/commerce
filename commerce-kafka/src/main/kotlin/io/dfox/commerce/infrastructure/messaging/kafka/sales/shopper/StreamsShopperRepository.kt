package io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperAlreadyExists
import io.dfox.commerce.domain.sales.shopper.ShopperEvent
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperNotFound
import io.dfox.commerce.domain.sales.shopper.ShopperRemoved
import io.dfox.commerce.domain.sales.shopper.ShopperRepository
import io.dfox.commerce.domain.sales.shopper.ShopperRepositoryError
import io.dfox.commerce.domain.sales.shopper.ShopperVersionConflict
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates

/**
 * Shoppers saved through Kafka Streams: a save is a command, which the task that owns the shopper's
 * partition checks and saves, and reads come from this node's copy of every shopper.
 *
 * @param aggregates the aggregates' topology, which runs the saves and holds this node's copy
 */
class StreamsShopperRepository(private val aggregates: StreamsAggregates) : ShopperRepository {

    private val spec = ShopperSpec.spec

    /** Reads the shopper from this node's copy */
    override suspend fun findShopper(id: ShopperId): Shopper? = aggregates.find(spec, id.toString())

    /** Proposes the event as a command, which the task that owns the shopper's partition checks and saves */
    override suspend fun save(event: ShopperEvent): Result<Unit, ShopperRepositoryError> =
        when (val reply = aggregates.propose(spec, event)) {
            CommandReply.Accepted -> Ok(Unit)
            CommandReply.AlreadyExists -> Err(ShopperAlreadyExists(event.id))
            CommandReply.Removed -> Err(ShopperRemoved(event.id))
            CommandReply.NotFound -> Err(ShopperNotFound(event.id))
            is CommandReply.Conflict -> Err(ShopperVersionConflict(event.id, reply.current, event.sequenceNumber))
            is CommandReply.Duplicate -> throw IllegalStateException("A shopper claims no unique keys, but ${reply.key} was taken")
            is CommandReply.Refused -> throw IllegalStateException("A shopper refused their own event: ${reply.reason}")
            // Only other kinds of save get these
            is CommandReply.Rejected, is CommandReply.Handled, is CommandReply.Answered -> throw IllegalStateException("A shopper is saved as events they propose, but got $reply")
        }
}
