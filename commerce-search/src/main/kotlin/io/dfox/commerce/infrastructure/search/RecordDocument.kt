package io.dfox.commerce.infrastructure.search

import kotlin.time.Instant

/**
 * One record from a log, as a [RecordIndex] keeps it.
 *
 * @property id what tells it from every other record, such as its log and its place there
 * @property log the log it's in, such as "carts"
 * @property key the key it was published under, such as a cart's ID
 * @property type what kind of record it is, such as "CartItemAdded"
 * @property level how a log treats it, such as "WARN" for a refusal
 * @property writtenAt when it was written, as its writer stamped it, which for an aggregate's event is when the
 * command that saved it was sent
 * @property correlationId the work it was written for, or null if it doesn't say
 * @property actor who started that work, or null if it doesn't say
 * @property via the subscription or job that wrote it, or null if none did
 * @property details the record as JSON, as the application's log writes it, which the index keeps
 * but never searches
 */
data class RecordDocument(
    val id: String,
    val log: String,
    val key: String,
    val type: String,
    val level: String,
    val writtenAt: Instant,
    val correlationId: String?,
    val actor: String?,
    val via: String?,
    val details: String
)
