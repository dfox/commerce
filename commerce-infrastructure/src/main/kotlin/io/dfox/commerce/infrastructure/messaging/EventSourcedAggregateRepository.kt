package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrElse
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.cluster.NodeAnswer
import io.dfox.commerce.infrastructure.store.Store
import kotlin.reflect.KClass

/**
 * An [EventSourcedRepository] whose aggregates change only by saving an event. Only the node that
 * owns an aggregate's stream may save it, so a repository's [save] checks and records the event
 * inside [saving], which sends the event to that node if it isn't this one. The owner's copy of
 * the same repository then saves it with its own [save].
 *
 * [mapping] writes an event as it's sent to its owner, and what the owner refuses is read back as
 * one of [family], so a caller sees the same error wherever its aggregate is saved.
 */
abstract class EventSourcedAggregateRepository<K : Any, E : Any, F : DomainError>(
    aggregates: AggregateLog<E>,
    store: Store,
    keyOf: (E) -> K,
    private val mapping: AvroMapping<E>,
    private val family: KClass<F>
) : EventSourcedRepository<K, E>(aggregates, store, keyOf) {

    /** Saves [event] with [saving], which is also how a save that another node sent is made */
    abstract suspend fun save(event: E): Result<Unit, F>

    /**
     * Runs [block], which checks and records [event], as the only save of its aggregate anywhere,
     * so nothing can change the aggregate between the check and the record.
     *
     * If this node owns the event's stream, [block] runs here holding the aggregate's lock.
     * Otherwise [event] is sent to the node that does, whose [save] runs the block there, and
     * what it refused is read back as one of [family].
     */
    protected suspend fun saving(event: E, block: suspend () -> Result<Unit, F>): Result<Unit, F> {
        val nodes = aggregates.nodes
        val stream = aggregates.log.streamOf(event)
        if (nodes == null || aggregates.ownership.owns(stream)) {
            return withLock(keyOf(event), block)
        }
        return when (val reply = nodes.send(stream, savePath, AvroCodec.encodeValue(mapping.toAvro(event)))) {
            is NodeReply.Done -> Ok(Unit)
            is NodeReply.Refused -> Err(refusalOf(reply.body, family))
        }
    }

    override val requests: Map<String, suspend (ByteArray) -> NodeAnswer>
        get() = super.requests + mapOf(savePath to { body -> saveSent(body) })

    private val savePath: String
        get() = "save/${aggregates.log.name}"

    /**
     * Saves an event that another node sent, if this node owns its stream. It's checked here
     * first, so that a stream that has moved since is answered as not owned, rather than sent on.
     */
    private suspend fun saveSent(body: ByteArray): NodeAnswer {
        val event = AvroCodec.decodeValue(body).andThen(mapping::fromAvro).getOrElse { error ->
            throw IllegalStateException("A save sent for ${aggregates.log.name} can't be read: ${error.reason}")
        }
        if (!aggregates.ownership.owns(aggregates.log.streamOf(event))) {
            return NodeAnswer.NotOwner
        }
        return save(event).mapBoth(
            success = { NodeAnswer.Done() },
            failure = { error -> NodeAnswer.Refused(RemoteAvro.encodeRefusal(error)) }
        )
    }
}
