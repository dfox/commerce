package io.dfox.commerce.infrastructure.messaging

/**
 * Where one kind of aggregate's changes are saved, with [log] as the record of truth: an event is
 * saved once the log has it. Each call records one aggregate's change, and writes to [log] alone.
 * What other contexts hear of a change is published afterwards from [log], by an
 * `IntegrationEventTranslator`.
 *
 * Only the node that [ownership] says owns an event's stream may record it. Its repository sends
 * a change to another node's entity to that node, through [nodes], which is null on a node alone.
 * Each record carries the epoch the node claimed its stream with, so if another node has claimed
 * it since, readers leave the record out. A node that was paused can't know that, so it asks after
 * writing whether its claim is still the latest, and refuses to say the change was saved if not.
 *
 * Its repository records how long each step of a save takes in [timings], which every repository
 * on the node shares.
 */
class AggregateLog<E : Any>(
    val log: EventLog<E>,
    val ownership: Ownership = SoleOwner,
    val nodes: Nodes? = null,
    val timings: SaveTimings = SaveTimings()
) {

    /**
     * Returns once [event] is in its log, saying where it went
     *
     * @throws IllegalStateException if another node owns [event]'s stream, which only a node that
     * hasn't been told of its partitions moving would ask, or has claimed it since, in which case
     * readers may leave the event out, so the caller can't count it as saved
     */
    @IgnorableReturnValue
    suspend fun record(event: E): LogPosition {
        val stream = log.streamOf(event)
        val owned = ownership.owned()
        val epoch = if (owned == null) EventLog.UNFENCED else owned[stream]
            ?: throw IllegalStateException("${log.name} $stream is owned by another node")
        val position = log.publish(event, epoch)
        if (!ownership.holds(stream, epoch)) {
            throw IllegalStateException("${log.name} $stream was claimed by another node while $position was written")
        }
        return position
    }
}
