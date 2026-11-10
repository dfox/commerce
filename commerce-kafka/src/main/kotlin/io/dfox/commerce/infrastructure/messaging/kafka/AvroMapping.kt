package io.dfox.commerce.infrastructure.messaging.kafka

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
internal interface AvroMapping<E : Any> {
    fun toAvro(event: E): SpecificRecord

    /**
     * [record] as an event of this family, or why it can't be one, such as a type the family
     * doesn't have or a value the domain refuses
     */
    fun fromAvro(record: Any): Result<E, EventDecodeFailed>
}

/** A record of a type that the family doesn't have, such as one a newer writer added */
internal fun unknown(record: Any): Result<Nothing, EventDecodeFailed> =
    Err(EventDecodeFailed("Unknown event ${(record as? GenericContainer)?.schema?.fullName ?: record.javaClass.name}"))
