package io.dfox.commerce.infrastructure.messaging

/**
 * Where a repository puts the events of a change, in the same step as the change, such as in the
 * same database transaction. A relay then takes them to a log, since a database and a broker
 * can't be written in one step.
 */
interface Outbox<E> {
    /** Never suspends, so a repository can call it from inside its lock */
    fun append(event: E)
}
