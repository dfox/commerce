package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.service.ServiceError
import kotlin.reflect.KClass

/** A record that couldn't be read as an event, such as one of a type its reader doesn't know */
data class EventDecodeFailed(val reason: String): ServiceError

/**
 * A family of events, such as every [io.dfox.commerce.domain.sales.cart.CartEvent], as
 * [JsonMessages] writes them, kept in order by [key], such as the aggregate's ID. Each event is
 * read back as the type its envelope names, which must be one of the family's.
 */
class EventCodec<E : Any>(
    family: KClass<E>,
    private val key: (E) -> String
) {
    // Kotlin's reflection comes with Jackson's Kotlin module, which needs it too
    private val types: Map<String, Class<out E>> =
        family.sealedSubclasses.associate { type -> type.java.simpleName to type.java }

    fun keyOf(event: E): String = key(event)

    fun encode(event: E): String = JsonMessages.encode(event, key(event))

    fun decode(json: String): Result<E, EventDecodeFailed> =
        try {
            val envelope = JsonMessages.mapper.readTree(json)
            val type = envelope.path("type").asText()
            val eventType = types[type]
            if (eventType == null) {
                Err(EventDecodeFailed("Unknown event $type"))
            }
            else {
                Ok(JsonMessages.mapper.treeToValue(envelope.path("payload"), eventType))
            }
        } catch (e: Exception) {
            Err(EventDecodeFailed("Can't be read: ${e.message}"))
        }
}
