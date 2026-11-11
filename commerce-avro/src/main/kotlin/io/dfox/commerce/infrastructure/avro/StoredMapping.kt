package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord

/**
 * How one kind of state that a store keeps, such as each product, is written as Avro and read
 * back. A value read back is checked as the domain checks input, so a value the domain refuses is
 * an error. What an aggregate checks for itself throws instead, since only a store that was
 * corrupted could hold a value that breaks it.
 */
interface StoredMapping<V : Any> {
    fun toAvro(value: V): SpecificRecord

    /** [record] as a value of this kind, or why it can't be one */
    fun fromAvro(record: Any): Result<V, EventDecodeFailed>

    /** [value] as bytes that carry their type, for a store that keeps bytes */
    fun encode(value: V): ByteArray = AvroCodec.encodeValue(toAvro(value))

    fun decode(bytes: ByteArray): Result<V, EventDecodeFailed> = AvroCodec.decodeValue(bytes).andThen(::fromAvro)
}
