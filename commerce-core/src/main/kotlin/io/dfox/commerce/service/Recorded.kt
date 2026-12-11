package io.dfox.commerce.service

import kotlin.uuid.Uuid

/**
 * An event as its topic holds it, with the work it was written for, which is kept beside the event
 * rather than in it, since it says who acted rather than what changed.
 *
 * @property event the event
 * @property correlationId what ties it to everything else the same piece of work did, such as a
 * request, or null if the work had none, which only a test's does
 * @property actor who started the work that led to it, or null if that work named no one, which only
 * a test's does
 * @property via the subscription or periodic job that wrote it, or null if the actor's own request
 * did
 */
data class Recorded<out E : Any>(val event: E, val correlationId: Uuid?, val actor: Actor?, val via: String?) {
    /**
     * Keeps the work it was written for, and changes the event, such as to wrap it.
     *
     * @param transform makes the new event from the old
     * @return the new event, with the same correlation ID, actor and via
     */
    fun <T : Any> map(transform: (E) -> T): Recorded<T> = Recorded(event = transform(event), correlationId, actor, via)
}
