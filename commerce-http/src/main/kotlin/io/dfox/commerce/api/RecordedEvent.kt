package io.dfox.commerce.api

import com.fasterxml.jackson.annotation.JsonUnwrapped
import io.dfox.commerce.service.Recorded

/**
 * An event for clients, with who it was for. It's written as the event's own fields, with [actor]
 * and [via] beside them, so a client reads it as the event with two more fields.
 *
 * @property event the event
 * @property actor who started the work it came from, or null if its record doesn't say, such as one
 * written before the topics kept actors
 * @property via the subscription or periodic job that wrote it, or null if the actor's own request did
 */
data class RecordedEvent(
    @get:JsonUnwrapped val event: Event,
    val actor: Actor?,
    val via: String?
)

/**
 * Maps a recorded event for clients, with [mapping] for the event itself.
 *
 * @param mapping maps the event, such as its family's `toApi`
 * @return its [RecordedEvent]
 */
fun <E : Any> Recorded<E>.toApi(mapping: (E) -> Event): RecordedEvent =
    RecordedEvent(mapping(event), actor?.toApi(), via)
