package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.StoredMapping
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord

/** State that is only ever its first event, such as a finished restock, kept as [events] writes it */
internal class StoredEvent<E : Any>(private val events: AvroMapping<E>) : StoredMapping<E> {
    override fun toAvro(value: E): SpecificRecord = events.toAvro(value)

    override fun fromAvro(record: Any): Result<E, EventDecodeFailed> = events.fromAvro(record)
}
