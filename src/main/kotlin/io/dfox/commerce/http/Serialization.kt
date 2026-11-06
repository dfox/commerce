package io.dfox.commerce.http

import com.fasterxml.jackson.databind.DeserializationContext
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.deser.std.FromStringDeserializer
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.databind.ser.std.ToStringSerializer
import com.fasterxml.jackson.module.kotlin.jacksonObjectMapper
import io.ktor.serialization.jackson.*
import io.ktor.server.application.*
import io.ktor.server.plugins.contentnegotiation.*
import kotlin.time.Instant
import kotlin.uuid.Uuid

val commerceJacksonModule = SimpleModule("commerce").apply {
    addStringType(Uuid::parse)
    addStringType { Instant.parse(it) }
}

val commerceObjectMapper = jacksonObjectMapper().registerModule(commerceJacksonModule)

fun Application.configureSerialization() {
    install(ContentNegotiation) {
        jackson {
            registerModule(commerceJacksonModule)
            // Otherwise a price of 19.99 would silently be read as 19 cents
            disable(DeserializationFeature.ACCEPT_FLOAT_AS_INT)
        }
    }
}

private inline fun <reified T : Any> SimpleModule.addStringType(crossinline parse: (String) -> T) {
    addSerializer(T::class.java, ToStringSerializer(T::class.java))
    addDeserializer(T::class.java, object : FromStringDeserializer<T>(T::class.java) {
        override fun _deserialize(value: String, ctxt: DeserializationContext): T = parse(value)
    })
}
