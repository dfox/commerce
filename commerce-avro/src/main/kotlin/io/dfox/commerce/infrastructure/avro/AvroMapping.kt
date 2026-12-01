package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.generic.GenericContainer
import org.apache.avro.specific.SpecificRecord

/**
 * How a family of events, such as every sales integration event, is written as Avro and read back.
 * Each event has its own record type, so its schema can change on its own. Writing matches on the
 * family exhaustively, so a new event doesn't build until it has a schema.
 */
interface AvroMapping<E : Any> {
    /**
     * Writes an event as its record.
     *
     * @param event the event
     * @return its record, of the event's own type
     */
    fun toAvro(event: E): SpecificRecord

    /**
     * Reads a record as an event of this family.
     *
     * @param record the record, as [AvroCodec.decode] read it
     * @return the event, or why it can't be one, such as a type the family doesn't have or a value
     * the domain refuses
     */
    fun fromAvro(record: Any): Result<E, EventDecodeFailed>
}

/**
 * Refuses a record of a type that a family doesn't have, such as one a newer writer added.
 *
 * @param record the record
 * @return an [EventDecodeFailed] naming its type
 */
fun unknown(record: Any): Result<Nothing, EventDecodeFailed> =
    Err(EventDecodeFailed("Unknown event ${(record as? GenericContainer)?.schema?.fullName ?: record.javaClass.name}"))
