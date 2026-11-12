package io.dfox.commerce.infrastructure.messaging

/** [event] for [log] */
data class Publication<E : Any>(val log: EventLog<E>, val event: E)

/**
 * One aggregate's change: its event, in [stream], the aggregate's, whose owner is making the
 * change. Only [AggregateLog] can make one, which is what keeps a transaction to a single
 * aggregate's change.
 */
class AggregateChange internal constructor(val stream: String, val publication: Publication<*>)

/**
 * Publishes an aggregate's change in a transaction of its stream's own, so that a node that has
 * lost the stream to another can't publish it: a broker refuses the transaction. It takes an
 * [AggregateChange], so that a transaction never holds more than one aggregate's change: an
 * aggregate is the only boundary that the application keeps consistent at once.
 */
interface LogTransactions {
    /** Returns once [change] is in its log, saying where it went, or throws having published nothing */
    suspend fun publish(change: AggregateChange): LogPosition
}

/** Logs in memory, which only one node writes, so there's no one to fence off */
object InMemoryLogTransactions : LogTransactions {
    override suspend fun publish(change: AggregateChange): LogPosition = change.publication.publish()

    private suspend fun <E : Any> Publication<E>.publish() = log.publish(event)
}
