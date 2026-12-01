package io.dfox.commerce.infrastructure.messaging

/**
 * Where a repository puts the events of a change, in the same step as the change, such as in the
 * same database transaction. A relay then takes them to a log, since a database and a broker
 * can't be written in one step.
 */
interface Outbox<E> {
    /**
     * Adds an event for the relay to take. It never suspends, so a repository can call it from
     * inside its lock.
     *
     * @param event the event
     */
    fun append(event: E)
}
