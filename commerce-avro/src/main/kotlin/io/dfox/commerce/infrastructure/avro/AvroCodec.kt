package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.avro.Schema
import org.apache.avro.message.BinaryMessageDecoder
import org.apache.avro.message.BinaryMessageEncoder
import org.apache.avro.specific.SpecificData
import org.apache.avro.specific.SpecificRecord
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Writes records as Avro's single-object encoding, which puts a fingerprint of the writer's schema
 * in front of the bytes, and reads them back as the generated class that the record's type names,
 * which is kept beside the bytes: in a header on a topic, or in front of the bytes in a store.
 * Both sides have the generated classes, so no registry is needed. The topics keep
 * every record for good, so a reader also knows every earlier version of each schema, from the
 * history that `recordSchemas` keeps, and a record written with any other fails to decode.
 *
 * A registry is what lets separately deployed services share schemas and refuse an incompatible
 * change. Every context here is in one process, built from the same IDL, so it would add a server
 * without adding a check.
 */
object AvroCodec {

    init {
        trustEventClasses()
    }

    // Each is safe to share between threads, and is built from its class's own model, which knows
    // its logical types, such as uuid
    private val encoders = ConcurrentHashMap<Schema, BinaryMessageEncoder<SpecificRecord>>()

    private val decoders = ConcurrentHashMap<String, BinaryMessageDecoder<Any>>()

    private val json = ObjectMapper()

    /**
     * Names a record's type, which is kept beside its bytes.
     *
     * @param record the record
     * @return the type that names its class, such as "io.dfox.commerce.avro.sales.SaleRecorded"
     */
    fun typeOf(record: SpecificRecord): String = record.schema.fullName

    /**
     * Writes a record without its type, which the caller keeps beside the bytes.
     *
     * @param record the record
     * @return its bytes, with its schema's fingerprint in front
     */
    fun encode(record: SpecificRecord): ByteArray {
        val encoder = encoders.computeIfAbsent(record.schema) { schema ->
            BinaryMessageEncoder(SpecificData.getForSchema(schema), schema)
        }
        return encoder.encode(record).toByteArray()
    }

    /**
     * Reads a record that [encode] wrote. Bytes can come from outside the process, so an unknown or
     * untrusted type, or bytes that aren't this encoding of a schema this reader has, are a failure
     * to decode.
     *
     * @param type the record's type, as [typeOf] named it
     * @param bytes its bytes
     * @return the record, as the generated class that [type] names, or why it can't be read
     */
    fun decode(type: String, bytes: ByteArray): Result<Any, EventDecodeFailed> {
        // A class that fails as it's loaded throws an error rather than an exception, which nothing
        // that reads a log would catch. A name in the wrong case does, on a filesystem that ignores case.
        val decoder = try {
            decoderFor(type)
        } catch (_: LinkageError) {
            null
        } ?: return Err(EventDecodeFailed("Can't be read: unknown type $type"))
        return try {
            Ok(decoder.decode(bytes))
        } catch (e: Exception) {
            Err(EventDecodeFailed("Can't be read as $type: $e"))
        }
    }

    /**
     * Writes a record as one value, with its type in front of its bytes, for a store, which has
     * nowhere else to keep the type.
     *
     * @param record the record
     * @return its type and bytes
     */
    fun encodeValue(record: SpecificRecord): ByteArray = typeOf(record).toByteArray() + VALUE_SEPARATOR + encode(record)

    /**
     * Reads a value that [encodeValue] wrote, as [decode] reads it.
     *
     * @param value the type and bytes
     * @return the record, or why it can't be read
     */
    fun decodeValue(value: ByteArray): Result<Any, EventDecodeFailed> {
        val separator = value.indexOf(VALUE_SEPARATOR)
        if (separator < 0) {
            return Err(EventDecodeFailed("Can't be read: no type before the bytes"))
        }
        return decode(String(value, 0, separator), value.copyOfRange(separator + 1, value.size))
    }

    /** A decoder for [type], or null if it isn't a generated event class */
    private fun decoderFor(type: String): BinaryMessageDecoder<Any>? =
        decoders[type] ?: classOf(type)?.let { recordClass ->
            val model = SpecificData.getForClass(recordClass)
            BinaryMessageDecoder<Any>(model, model.getSchema(recordClass))
                .apply { historyOf(type).forEach { schema -> addSchema(schema) } }
                .also { decoders[type] = it }
        }

    /** Every version of [type]'s schema that has been recorded, or none if it has no history */
    private fun historyOf(type: String): List<Schema> =
        AvroCodec::class.java.getResourceAsStream("/avro-history/$type.json")
            ?.use { stream -> json.readTree(stream).map { version -> Schema.Parser().parse(version.toString()) } }
            .orEmpty()

    // The package is checked before loading, so a header can't make any other class load
    private fun classOf(type: String): Class<*>? =
        try {
            type.takeIf { it.startsWith(EVENT_PACKAGE) }
                ?.let { Class.forName(it, true, AvroCodec::class.java.classLoader) }
                ?.takeIf { SpecificRecord::class.java.isAssignableFrom(it) }
        } catch (_: ClassNotFoundException) {
            null
        }

    // A type name is a Java class name, which never holds a zero byte
    private const val VALUE_SEPARATOR: Byte = 0

    private fun ByteBuffer.toByteArray(): ByteArray = ByteArray(remaining()).also { get(it) }
}
