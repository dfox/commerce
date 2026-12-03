package io.dfox.commerce.infrastructure.messaging

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.cfg.JsonNodeFeature
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.validation.ValidationError
import java.util.Locale
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** An error inside a message says which one it is, since several have the same fields or none */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
private interface TypedError

/**
 * How messages are written as JSON for people to read: in the application's log, and as the
 * payload of an [OperationRecord]. This isn't how events travel between contexts, which is up to
 * each [EventLog], so they're written by reflection with no annotations in the domain. Each is
 * written in the envelope `{"type", "level", "key", "payload"}`, where the level says how a log
 * should treat it.
 */
object JsonMessages {

    /**
     * Writes messages as JSON, and reads an operation's payload back to log it.
     *
     * Its settings stay out of the domain as annotations. IDs and times are written as strings, as
     * the API writes them. A failure's stack trace goes in the envelope rather than its payload,
     * some reservation and checkout statuses have no fields for JSON to show, and a locale is
     * written as its tag, such as es-MX, as the API writes it.
     */
    val mapper: ObjectMapper = jacksonObjectMapper()
        // An operation's payload is read back to be logged, so 10.00 must stay 10.00, not 10.0
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
        .registerModule(
            SimpleModule("messages").apply {
                addSerializer(Uuid::class.java, ToStringSerializer(Uuid::class.java))
                addSerializer(Instant::class.java, ToStringSerializer(Instant::class.java))
                addSerializer(Throwable::class.java, ToStringSerializer(Throwable::class.java))
                addSerializer(ReservationStatus::class.java, ToStringSerializer(ReservationStatus::class.java))
                addSerializer(CheckoutStatus::class.java, ToStringSerializer(CheckoutStatus::class.java))
                addSerializer(LogPosition::class.java, ToStringSerializer(LogPosition::class.java))
                addSerializer(LogRecord::class.java, LogRecordSerializer)
                addSerializer(Locale::class.java, object : JsonSerializer<Locale>() {
                    override fun serialize(value: Locale, generator: JsonGenerator, provider: SerializerProvider) {
                        generator.writeString(value.toLanguageTag())
                    }
                })
                addKeySerializer(Locale::class.java, object : JsonSerializer<Locale>() {
                    override fun serialize(value: Locale, generator: JsonGenerator, provider: SerializerProvider) {
                        generator.writeFieldName(value.toLanguageTag())
                    }
                })
                setMixInAnnotation(ValidationError::class.java, TypedError::class.java)
                setMixInAnnotation(DomainError::class.java, TypedError::class.java)
            }
        )

    /**
     * Says how a log should treat a message.
     *
     * @param message the message
     * @return "ERROR" for a failure in background work, "WARN" for a refusal, and "INFO" for
     * anything else
     */
    fun levelOf(message: Any): String =
        when (message) {
            // This comes first because a failure can also be a service's error
            is ServiceFailure -> "ERROR"
            is ServiceError, is PaymentFailed -> "WARN"
            else -> "INFO"
        }

    /**
     * Puts a message in its envelope, for the application's log.
     *
     * @param message the message
     * @param key the key it was published under
     * @return the envelope, with [message] as its payload
     */
    fun envelope(message: Any, key: String): ObjectNode =
        mapper.createObjectNode()
            .put("type", message.javaClass.simpleName)
            .put("level", levelOf(message))
            .put("key", key)
            .set("payload", mapper.valueToTree<JsonNode>(message))

    /**
     * Puts a record's message in its envelope, for the application's log and the index of records.
     * An operation was written as JSON by the service that reported it, so its envelope is made from
     * that, with a failure's stack trace beside its payload. Anything else is written here.
     *
     * @param message the record's message
     * @param key the key it was published under
     * @return the envelope
     */
    fun recordEnvelope(message: Any, key: String): ObjectNode =
        if (message is OperationRecord) {
            mapper.createObjectNode()
                .put("type", message.type)
                .put("level", message.level)
                .put("key", key)
                .set<ObjectNode>("payload", mapper.readTree(message.payload))
                .apply { message.stackTrace?.let { put("stackTrace", it) } }
        }
        else {
            envelope(message, key)
        }

    /**
     * Writes a record as a person reads it, with its message in its envelope, or what went wrong
     * reading it if it can't be read.
     *
     * @param record the record
     * @return its type, level and envelope
     */
    fun recordJson(record: LogRecord<*>): RecordJson {
        val envelope = record.event.mapBoth(
            success = { event -> recordEnvelope(event, record.key) },
            failure = { error -> envelope(error, record.key) }
        )
        return RecordJson(type = envelope.path("type").asText(), level = envelope.path("level").asText(), json = envelope.toString())
    }

    /**
     * Writes a service's event or error as the operations topic holds it.
     *
     * @param message the event or error
     * @param source the service that reported it, such as "cart"
     * @return the record, with a failure's stack trace beside its payload
     */
    fun operation(message: Any, source: String): OperationRecord =
        OperationRecord(
            type = message.javaClass.simpleName,
            level = levelOf(message),
            source,
            payload = mapper.writeValueAsString(message),
            stackTrace = (message as? ServiceFailure)?.cause?.stackTraceToString()
        )
}

/**
 * A record as [JsonMessages] writes it for people to read.
 *
 * @property type what kind of message it holds, such as "CartItemAdded"
 * @property level how a log treats it, such as "WARN"
 * @property json its envelope, as JSON
 */
data class RecordJson(val type: String, val level: String, val json: String)

/** A record as a person needs to find it: where it is, and its event or why it couldn't be read */
private object LogRecordSerializer : JsonSerializer<LogRecord<*>>() {
    override fun serialize(value: LogRecord<*>, generator: JsonGenerator, provider: SerializerProvider) {
        generator.writeStartObject()
        generator.writeStringField("log", value.log)
        generator.writeStringField("position", value.position.toString())
        generator.writeStringField("key", value.key)
        value.event.mapBoth(
            success = { event -> provider.defaultSerializeField("event", event, generator) },
            failure = { error -> generator.writeStringField("unreadable", error.reason) }
        )
        generator.writeEndObject()
    }
}
