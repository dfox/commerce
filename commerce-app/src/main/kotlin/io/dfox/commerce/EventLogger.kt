package io.dfox.commerce

import com.fasterxml.jackson.annotation.JsonTypeInfo
import com.fasterxml.jackson.core.JsonGenerator
import com.fasterxml.jackson.databind.JsonNode
import com.fasterxml.jackson.databind.JsonSerializer
import com.fasterxml.jackson.databind.SerializerProvider
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.node.ObjectNode
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.Positioned
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.http.commerceObjectMapper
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
 * The message as JSON, with a type because most messages don't say what they are. An integration
 * event from an outbox is written as itself, with its position in the outbox.
 */
private fun toJson(message: Any): String =
    try {
        val event = if (message is Positioned<*>) message.event ?: message else message
        val json = eventMapper.valueToTree<JsonNode>(event)
        if (json is ObjectNode) {
            val typed = eventMapper.createObjectNode().put("type", event.javaClass.simpleName)
            if (message is Positioned<*>) {
                typed.put("position", message.position)
            }
            typed.setAll<ObjectNode>(json).toString()
        }
        else {
            json.toString()
        }
    } catch (e: IllegalArgumentException) {
        // A message that can't be converted must not stop everything after it from being logged
        "$message"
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
