package io.dfox.commerce

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.core.JsonProcessingException
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.http.commerceObjectMapper
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceFailure
import io.dfox.commerce.validation.ValidationError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import java.util.Locale

private val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger")

/** An error inside a message says which one it is, since several have the same fields or none */
@JsonTypeInfo(use = JsonTypeInfo.Id.NAME, include = JsonTypeInfo.As.PROPERTY, property = "type")
private interface TypedError

// These stay out of the domain as annotations. A failure's stack trace goes to logback rather than
// into its JSON, some reservation and checkout statuses have no fields for JSON to show, and a locale is written
// as its tag, such as es-MX, as the API writes it.
private val eventMapper = commerceObjectMapper.copy().registerModule(
    SimpleModule("eventLogger").apply {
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

/**
 * The message as JSON, with a type because most messages don't say what they are. A record from
 * an event log is written as its envelope, which names its type, with where it is in its log.
 */
private fun toJson(message: Any): String =
    try {
        if (message is LogRecord) {
            recordJson(message)
        }
        else {
            messageJson(message)
        }
    } catch (e: IllegalArgumentException) {
        // A message that can't be converted must not stop everything after it from being logged
        "$message"
    } catch (e: JsonProcessingException) {
        "$message"
    }

private fun messageJson(message: Any): String {
    val json = eventMapper.valueToTree<JsonNode>(message)
    return if (json is ObjectNode) {
        eventMapper.createObjectNode().put("type", message.javaClass.simpleName).setAll<ObjectNode>(json).toString()
    }
    else {
        json.toString()
    }
}

private fun recordJson(record: LogRecord): String {
    val envelope = eventMapper.readTree(record.value)
    return if (envelope is ObjectNode) {
        eventMapper.createObjectNode()
            .set<ObjectNode>("type", envelope["type"])
            .put("log", record.log)
            .put("position", record.position.toString())
            .setAll<ObjectNode>(envelope)
            .toString()
    }
    else {
        record.value
    }
}

/**
 * Logs everything on [events], until this scope is cancelled. This is the only logging in the
 * application's own code, because its state and actions are all published. Events are info, errors
 * that a caller caused are warnings, and failures in background work are errors with their cause.
 */
fun CoroutineScope.launchEventLogger(events: Flow<Any>): Job = launch(Dispatchers.Default) {
    events.collect { message ->
        when (message) {
            // This comes first because a failure can also be a service's error
            is ServiceFailure -> logger.error(toJson(message), message.cause)
            is ServiceError, is PaymentFailed -> logger.warn(toJson(message))
            else -> logger.info(toJson(message))
        }
    }
}
