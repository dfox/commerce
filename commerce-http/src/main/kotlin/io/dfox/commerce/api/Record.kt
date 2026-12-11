package io.dfox.commerce.api

import com.fasterxml.jackson.annotation.JsonRawValue
import io.dfox.commerce.service.backoffice.RecordCursor
import io.dfox.commerce.service.backoffice.RecordView
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * One record from a topic, for clients, whatever kind it is. frontend/src/events/types.ts mirrors
 * this.
 *
 * @property id what tells it apart from every other record: its topic and its place there, written
 * so that a topic's records sort in order
 * @property log the topic it's in, such as "carts"
 * @property key the key it was published under
 * @property type what kind of record it is, such as "CartItemAdded"
 * @property level "ERROR" for a failure, "WARN" for a refusal, and "INFO" for anything else
 * @property writtenAt when it was written, as its writer stamped it, which for an aggregate's event
 * is when the command that saved it was sent
 * @property correlationId the work it was written for, or null if it doesn't say
 * @property actor who started that work, or null if it doesn't say
 * @property via the subscription or job that wrote it, or null if the actor's own request did
 * @property details the record as the application's log writes it, sent as JSON rather than as text
 */
data class Record(
    val id: String,
    val log: String,
    val key: String,
    val type: String,
    val level: String,
    val writtenAt: Instant,
    val correlationId: Uuid?,
    val actor: Actor?,
    val via: String?,
    @get:JsonRawValue val details: String
)

/**
 * Maps a record for clients.
 *
 * @return its [Record]
 */
fun RecordView.toApi(): Record =
    Record(
        id,
        log,
        key,
        type,
        level,
        writtenAt,
        correlationId,
        actor = actor?.toApi(),
        via,
        details
    )

/**
 * Writes a place in a page of records for clients.
 *
 * @return the cursor, which [recordCursor] reads back
 */
fun RecordCursor.toApi(): String = encode("$writtenAt $id")

/**
 * Reads a place in a page of records.
 *
 * @param cursor the cursor, as the client sent it
 * @return the place, or null if it can't be read
 */
fun recordCursor(cursor: String): RecordCursor? =
    decode(cursor)?.split(" ", limit = 2)?.takeIf { it.size == 2 }?.let { (writtenAt, id) ->
        Instant.parseOrNull(writtenAt)?.let { RecordCursor(it, id) }
    }
