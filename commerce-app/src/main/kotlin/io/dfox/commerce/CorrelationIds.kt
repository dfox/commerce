package io.dfox.commerce

import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import kotlinx.coroutines.withContext

/**
 * Handles every request with a [CorrelationId], so that the events and errors it causes carry it,
 * and sends it back in the X-Correlation-ID header, so someone reporting a problem can quote it. A
 * client may send its own, as a UUID, so that it knows the ID even if it never gets an answer, such
 * as a shopper who clicks "Pay" and loses their connection. Anything else is replaced with a new one.
 */
fun Application.correlateRequests() {
    intercept(ApplicationCallPipeline.Setup) {
        val correlationId = call.request.header(HttpHeaders.XCorrelationId)?.let(CorrelationId::parse) ?: CorrelationId.random()
        call.response.header(HttpHeaders.XCorrelationId, correlationId.toString())
        withContext(correlationId) { proceed() }
    }
}
