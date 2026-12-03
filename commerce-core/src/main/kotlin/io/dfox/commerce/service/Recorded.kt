package io.dfox.commerce.service

/**
 * An event as its topic holds it, with who it was for and what wrote it, which are kept beside the
 * event rather than in it, since they say who acted rather than what changed.
 *
 * @property event the event
 * @property actor who started the work that led to it, or null if that work named no one, which only
 * a test's does
 * @property via the subscription or periodic job that wrote it, or null if the actor's own request
 * did
 */
data class Recorded<out E : Any>(val event: E, val actor: Actor?, val via: String?) {
    /**
     * Keeps who acted and what wrote it, and changes the event, such as to wrap it.
     *
     * @param transform makes the new event from the old
     * @return the new event, with the same actor and via
     */
    fun <T : Any> map(transform: (E) -> T): Recorded<T> = Recorded(transform(event), actor, via)
}
