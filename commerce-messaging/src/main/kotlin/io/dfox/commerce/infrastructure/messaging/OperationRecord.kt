package io.dfox.commerce.infrastructure.messaging

/**
 * What a service did, or an error it returned, as the operations topic holds it. There are many
 * kinds and only people read them, so rather than each being its own type on the wire, the
 * [payload] is already written as JSON, and [type] and [level] say what it is and how a log
 * should treat it. A failure's [stackTrace] goes beside the payload.
 */
data class OperationRecord(
    val type: String,
    val level: String,
    val source: String,
    val payload: String,
    val stackTrace: String?
)
