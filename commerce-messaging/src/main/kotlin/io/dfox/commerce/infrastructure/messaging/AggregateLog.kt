package io.dfox.commerce.infrastructure.messaging

/**
 * Where one kind of aggregate's changes are saved, with [log] as the record of truth: an event is
 * saved once the log has it. Each call records one aggregate's change, which is the only thing a
 * transaction may hold. A change that other logs must hear of in the same step, such as an order
 * telling sales that it was placed, is published with them in one transaction, so a reader sees
 * all of it or none. A change with nothing else to publish needs no transaction.
 */
class AggregateLog<E : Any>(val log: EventLog<E>, private val transactions: LogTransactions) {

    /**
     * Returns once [event], and each of [alsoPublish], is in its log, saying where [event] went, or
     * throws having saved none
     */
    @IgnorableReturnValue
    suspend fun record(event: E, alsoPublish: List<Publication<*>> = emptyList()): LogPosition =
        if (alsoPublish.isEmpty()) {
            log.publish(event)
        }
        else {
            transactions.publishTogether(AggregateChange(listOf(Publication(log, event)) + alsoPublish)).first()
        }
}
