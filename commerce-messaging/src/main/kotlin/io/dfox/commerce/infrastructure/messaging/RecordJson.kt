package io.dfox.commerce.infrastructure.messaging

/**
 * A record as [JsonMessages] writes it for people to read.
 *
 * @property type what kind of message it holds, such as "CartItemAdded"
 * @property level how a log treats it, such as "WARN"
 * @property json its envelope, as JSON
 */
data class RecordJson(val type: String, val level: String, val json: String)
