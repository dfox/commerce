package io.dfox.commerce.infrastructure.messaging

/**
 * Where one kind of aggregate's changes are saved, with [log] as the record of truth: an event is
 * saved once the log has it. Each call records one aggregate's change, which is the only thing a
 * transaction may hold. A change that other logs must hear of in the same step, such as an order
 * telling sales that it was placed, is published with them in one transaction, so a reader sees
 * all of it or none.
 *
 * Only the node that [ownership] says owns an event's stream may record it. Its repository sends
 * a change to another node's entity to that node, through [nodes], which is null on a node alone. Every change is a
 * transaction, even one with nothing else to publish, because a broker refuses a transaction from
 * a node that has lost its stream to another, which is what keeps a paused node from writing.
 */
class AggregateLog<E : Any>(
    val log: EventLog<E>,
    private val transactions: LogTransactions,
    val ownership: Ownership = SoleOwner,
    val nodes: Nodes? = null
) {

    /**
     * Returns once [event], and each of [alsoPublish], is in its log, saying where [event] went, or
     * throws having saved none
     *
     * @throws IllegalStateException if another node owns [event]'s stream, which only a node that
     * hasn't been told of its partitions moving would ask
     */
    @IgnorableReturnValue
    suspend fun record(event: E, alsoPublish: List<Publication<*>> = emptyList()): LogPosition {
        val stream = log.streamOf(event)
        // Phase 2 of docs/cluster.md sends a save to its owner rather than refusing it
        if (!ownership.owns(stream)) {
            throw IllegalStateException("${log.name} $stream is owned by another node")
        }
        return transactions.publishTogether(AggregateChange(stream, listOf(Publication(log, event)) + alsoPublish)).first()
    }
}
