package io.dfox.commerce.infrastructure.messaging

import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/**
 * Marks work whose reads must first bring the store up to its topic's end, which a [Subscription]
 * gives its handler. A handler can hear of a change before the store has its event, since a
 * translator reads the topic too, so without this it could read a copy that doesn't show it yet.
 * Other reads take the store as it is: a save returns once the store has its event, so a request
 * still sees what it saved.
 */
class CaughtUpReads private constructor() : AbstractCoroutineContextElement(Key) {
    companion object Key : CoroutineContext.Key<CaughtUpReads> {
        val element = CaughtUpReads()
    }
}
