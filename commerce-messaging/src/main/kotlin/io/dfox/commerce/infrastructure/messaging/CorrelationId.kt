package io.dfox.commerce.infrastructure.messaging

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext
import kotlin.uuid.Uuid

/**
 * What ties together everything one piece of work caused, such as an HTTP request and what other
 * contexts do because of it, so that it can all be found together. It rides in the coroutine
 * context, so the domain and services never see it, and a log writes it beside each record it
 * publishes in that context. Work that no request started, such as a periodic job's run, gets one
 * of its own.
 */
data class CorrelationId(val value: Uuid) : AbstractCoroutineContextElement(CorrelationId) {
    override fun toString() = value.toString()

    companion object Key : CoroutineContext.Key<CorrelationId> {
        fun random() = CorrelationId(Uuid.random())

        /** The ID [text] names, or null if it isn't a UUID */
        fun parse(text: String): CorrelationId? = Uuid.parseOrNull(text)?.let(::CorrelationId)
    }
}
