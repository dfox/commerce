package io.dfox.commerce.http

import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.KeyDeserializer
import com.fasterxml.jackson.databind.deser.std.FromStringDeserializer
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.ktor.serialization.jackson.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import kotlin.time.Instant
import kotlin.uuid.Uuid

/** How Jackson reads and writes the types the API's types hold, such as a [Uuid] as a string */
val commerceJacksonModule = SimpleModule("commerce").apply {
    addStringType(Uuid::parse)
    addStringType { Instant.parse(it) }
    // A map keyed by an ID is written with the ID as a string, which only a key deserializer reads back
    addKeyDeserializer(Uuid::class.java, object : KeyDeserializer() {
        override fun deserializeKey(key: String, ctxt: DeserializationContext): Any = Uuid.parse(key)
    })
}

/**
 * Reads and writes the API's types as JSON, as the routes do, for what does so outside a route,
 * such as an event stream or the simulated shoppers
 */
val commerceObjectMapper = jacksonObjectMapper().registerModule(commerceJacksonModule)

/** Reads and writes the API's types as JSON */
fun Application.configureSerialization() {
    install(ContentNegotiation) {
        jackson {
            registerModule(commerceJacksonModule)
            // Otherwise a quantity of 1.5 would silently be read as 1
            disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        }
    }
}

/** Reads and writes a [T] as a string, read with [parse] and written with `toString` */
private inline fun <reified T : Any> SimpleModule.addStringType(crossinline parse: (String) -> T) {
    addSerializer(T::class.java, ToStringSerializer(T::class.java))
    addDeserializer(T::class.java, object : FromStringDeserializer<T>(T::class.java) {
        override fun _deserialize(value: String, ctxt: DeserializationContext): T = parse(value)
    })
}
