package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.StoredMapping
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord

/**
 * The mapping for state that is only ever its first event, such as a finished restock.
 *
 * @param events how the event is written
 */
internal class StoredEvent<E : Any>(private val events: AvroMapping<E>) : StoredMapping<E> {
    /** Writes the event as its own record */
    override fun toAvro(value: E): SpecificRecord = events.toAvro(value)

    /** Reads the record as an event */
    override fun fromAvro(record: Any): Result<E, EventDecodeFailed> = events.fromAvro(record)
}
