package io.dfox.commerce.infrastructure.messaging

/** [event] for [log], to be published in the same transaction as an aggregate's change */
data class Publication<E : Any>(val log: EventLog<E>, val event: E)

/**
 * One aggregate's change: its event first, and then what other logs hear of it. [stream] is the
 * aggregate's, whose owner is making the change. Only [AggregateLog] can make one, which is what
 * keeps a transaction to a single aggregate's change.
 */
class AggregateChange internal constructor(val stream: String, val publications: List<Publication<*>>)

/**
 * Publishes to several logs as one, so that a reader sees every record or none of them. It takes
 * an [AggregateChange], so that a transaction never holds more than one aggregate's change: an
 * aggregate is the only boundary that the application keeps consistent at once.
 */
interface LogTransactions {
    /**
     * Returns once every one of [change]'s publications is in its log, saying where each went, in
     * the same order, or throws having published none
     */
    suspend fun publishTogether(change: AggregateChange): List<LogPosition>
}

/**
 * Logs in memory, where a publish can't fail, so publishing each in turn publishes them all. A
 * reader can see the first a moment before the last, which a broker's transaction would prevent.
 */
object InMemoryLogTransactions : LogTransactions {
    override suspend fun publishTogether(change: AggregateChange): List<LogPosition> =
        change.publications.map { it.publish() }

    private suspend fun <E : Any> Publication<E>.publish() = log.publish(event)
}
