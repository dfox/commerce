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
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.http.commerceObjectMapper
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.validation.ValidationError
import java.util.Locale

/** An error inside a message says which one it is, since several have the same fields or none */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
private interface TypedError

/**
 * How the application's own messages are written as JSON: domain events, and services' events and
 * errors. Only this application reads them, so they're written by reflection, unlike integration
 * events, which are a contract between contexts. Each is written in the envelope
 * `{"type", "level", "key", "payload"}`, where the level says how a log should treat it.
 */
object JsonMessages {

    // These stay out of the domain as annotations. A failure's stack trace goes in the envelope
    // rather than its payload, some reservation and checkout statuses have no fields for JSON to
    // show, and a locale is written as its tag, such as es-MX, as the API writes it.
    val mapper: ObjectMapper = commerceObjectMapper.copy()
        // A computed property, such as an order's total, is written for people to read but isn't read back
        .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES)
        // Money is held to its currency's places, so 10.00 must be read back as 10.00, not 10.0
        .enable(DeserializationFeature.USE_BIG_DECIMAL_FOR_FLOATS)
        .configure(JsonNodeFeature.STRIP_TRAILING_BIGDECIMAL_ZEROES, false)
        .registerModule(
            SimpleModule("messages").apply {
                addSerializer(Throwable::class.java, ToStringSerializer(Throwable::class.java))
                addSerializer(ReservationStatus::class.java, ToStringSerializer(ReservationStatus::class.java))
                addSerializer(CheckoutStatus::class.java, ToStringSerializer(CheckoutStatus::class.java))
                addSerializer(LogPosition::class.java, ToStringSerializer(LogPosition::class.java))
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

    /** How a log should treat a message: failures in background work are errors, refusals are warnings */
    fun levelOf(message: Any): String =
        when (message) {
            // This comes first because a failure can also be a service's error
            is ServiceFailure -> "ERROR"
            is ServiceError, is PaymentFailed -> "WARN"
            else -> "INFO"
        }

    /** [message] in its envelope, with a failure's stack trace beside its payload */
    fun encode(message: Any, key: String): String {
        val envelope = mapper.createObjectNode()
            .put("type", message.javaClass.simpleName)
            .put("level", levelOf(message))
            .put("key", key)
            .set<ObjectNode>("payload", mapper.valueToTree<JsonNode>(message))
        if (message is ServiceFailure) {
            envelope.put("stackTrace", message.cause.stackTraceToString())
        }
        return envelope.toString()
    }
}
