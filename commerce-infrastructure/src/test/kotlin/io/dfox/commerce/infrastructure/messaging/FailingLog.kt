package io.dfox.commerce.infrastructure.messaging

/**
 * Simulates a publish that fails once, the first time. If [lands], the record reaches [delegate]
 * and only the confirmation is lost, as when a broker takes a record but the answer times out.
 * Otherwise it never arrives. Either way the caller can't tell which happened.
 */
class FailingLog<E : Any>(
    private val delegate: EventLog<E>,
    private val lands: Boolean
) : EventLog<E> by delegate {

    @Volatile
    private var failed = false

    @IgnorableReturnValue
    override suspend fun publish(event: E, epoch: Long): LogPosition {
        if (!failed) {
            failed = true
            if (lands) {
                delegate.publish(event, epoch)
            }
            throw IllegalStateException("No confirmation from ${delegate.name}")
        }
        return delegate.publish(event, epoch)
    }
}
