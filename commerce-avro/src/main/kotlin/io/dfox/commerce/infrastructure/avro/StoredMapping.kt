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
    /**
     * Writes a value as its record.
     *
     * @param value the value
     * @return its record
     */
    fun toAvro(value: V): SpecificRecord

    /**
     * Reads a record as a value of this kind.
     *
     * @param record the record, as [AvroCodec.decodeValue] read it
     * @return the value, or why it can't be one
     */
    fun fromAvro(record: Any): Result<V, EventDecodeFailed>

    /**
     * Writes a value for a store that keeps bytes.
     *
     * @param value the value
     * @return its bytes, which carry their type
     */
    fun encode(value: V): ByteArray = AvroCodec.encodeValue(toAvro(value))

    /**
     * Reads a value that [encode] wrote.
     *
     * @param bytes the value's bytes
     * @return the value, or why it can't be read
     */
    fun decode(bytes: ByteArray): Result<V, EventDecodeFailed> = AvroCodec.decodeValue(bytes).andThen(::fromAvro)
}
