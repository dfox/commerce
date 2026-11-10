package io.dfox.commerce.infrastructure.messaging.kafka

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
import org.apache.kafka.common.header.Headers
import java.nio.ByteBuffer
import java.util.concurrent.ConcurrentHashMap

/**
 * Writes records as Avro's single-object encoding, which puts a fingerprint of the writer's schema
 * in front of the bytes, and names the record's type in a header, so a reader knows which class to
 * read it as. Both sides have the generated classes, so no registry is needed. The topics keep
 * every record for good, so a reader also knows every earlier version of each schema, from the
 * history that `recordSchemas` keeps, and a record written with any other fails to decode.
 *
 * A registry is what lets separately deployed services share schemas and refuse an incompatible
 * change. Every context here is in one process, built from the same IDL, so it would add a server
 * without adding a check.
 */
internal object AvroCodec {

    /** The header naming the record's type, such as "io.dfox.commerce.avro.sales.SaleRecorded" */
    const val TYPE_HEADER = "commerce.type"

    init {
        trustEventClasses()
    }

    // Each is safe to share between threads, and is built from its class's own model, which knows
    // its logical types, such as uuid
    private val encoders = ConcurrentHashMap<Schema, BinaryMessageEncoder<SpecificRecord>>()

    private val decoders = ConcurrentHashMap<String, BinaryMessageDecoder<Any>>()

    private val json = ObjectMapper()

    /** [record]'s bytes, adding its type to [headers] */
    fun encode(record: SpecificRecord, headers: Headers): ByteArray {
        val _ = headers.add(TYPE_HEADER, record.schema.fullName.toByteArray())
        val encoder = encoders.computeIfAbsent(record.schema) { schema ->
            BinaryMessageEncoder(SpecificData.getForSchema(schema), schema)
        }
        return encoder.encode(record).toByteArray()
    }

    /**
     * The record in [bytes], as the generated class its type header names. Bytes come from outside
     * the process, so a missing or untrusted type, or bytes that aren't this encoding of a schema
     * this reader has, are a failure to decode.
     */
    fun decode(headers: Headers, bytes: ByteArray): Result<Any, EventDecodeFailed> {
        val type = headers.lastHeader(TYPE_HEADER)?.value()?.let { String(it) }
            ?: return Err(EventDecodeFailed("Can't be read: no $TYPE_HEADER header"))
        val decoder = decoderFor(type)
            ?: return Err(EventDecodeFailed("Can't be read: unknown type $type"))
        return try {
            Ok(decoder.decode(bytes))
        } catch (e: Exception) {
            Err(EventDecodeFailed("Can't be read as $type: $e"))
        }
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

    private fun ByteBuffer.toByteArray(): ByteArray = ByteArray(remaining()).also { get(it) }
}
