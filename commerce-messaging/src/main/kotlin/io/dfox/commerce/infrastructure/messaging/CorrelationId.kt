package io.dfox.commerce.infrastructure.messaging

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.uuid.Uuid

/**
 * What ties together everything one piece of work caused, such as an HTTP request and what other
 * contexts do because of it, so that it can all be found together.
 *
 * It rides in the coroutine context, so the domain and services never see it, and a log writes it
 * beside each record it publishes in that context. Work that no request started, such as a periodic
 * job's run, gets one of its own.
 *
 * @property value the UUID it wraps
 */
data class CorrelationId(val value: Uuid) : AbstractCoroutineContextElement(CorrelationId) {
    /**
     * Writes the ID as it goes in a record's header and into logs.
     *
     * @return the UUID as text
     */
    override fun toString() = value.toString()

    /** The key the ID is found under in a coroutine context, which also makes IDs */
    companion object Key : CoroutineContext.Key<CorrelationId> {
        /**
         * Makes an ID for work that has none.
         *
         * @return a new, random ID
         */
        fun random(): CorrelationId = CorrelationId(Uuid.random())

        /**
         * Reads an ID, such as from a record's header.
         *
         * @param text the ID as text
         * @return the ID [text] names, or null if it isn't a UUID
         */
        fun parse(text: String): CorrelationId? = Uuid.parseOrNull(text)?.let(::CorrelationId)
    }
}
