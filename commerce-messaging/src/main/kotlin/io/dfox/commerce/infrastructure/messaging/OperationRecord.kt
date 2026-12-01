package io.dfox.commerce.infrastructure.messaging

/**
 * What a service did, or an error it returned, as the operations topic holds it. There are many
 * kinds and only people read them, so rather than each being its own type on the wire, its payload
 * is already written as JSON.
 *
 * @property type the message's class, such as "CartRefused"
 * @property level how a log should treat it, such as "WARN"
 * @property source the service that reported it, such as "cart", which the topic keeps it in order by
 * @property payload the message, as [JsonMessages] writes it
 * @property stackTrace a failure's stack trace, kept beside the payload, or null for anything else
 */
data class OperationRecord(
    val type: String,
    val level: String,
    val source: String,
    val payload: String,
    val stackTrace: String?
)
