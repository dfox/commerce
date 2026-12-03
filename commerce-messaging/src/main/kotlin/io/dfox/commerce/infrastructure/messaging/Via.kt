package io.dfox.commerce.infrastructure.messaging

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * The subscription or periodic job doing a piece of work, so a record can say what wrote it as well
 * as who the work was for, such as telling a shopper's own change to their cart from one a process
 * made. Like the [CorrelationId], it rides in the coroutine context, and a log writes it beside each
 * record it publishes in that context. A request's own work has none.
 *
 * @property name the subscription's or job's name
 */
data class Via(val name: String) : AbstractCoroutineContextElement(Via) {
    /**
     * Writes the name as it goes in a record's header and into logs.
     *
     * @return the name
     */
    override fun toString() = name

    /** The key it's found under in a coroutine context */
    companion object Key : CoroutineContext.Key<Via>
}
