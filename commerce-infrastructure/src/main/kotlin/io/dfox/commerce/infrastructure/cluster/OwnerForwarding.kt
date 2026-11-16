package io.dfox.commerce.infrastructure.cluster

import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.SoleOwner
import io.dfox.commerce.infrastructure.messaging.owns
import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*

/** What [OwnerForwarding] needs to know which requests to pass on, and where */
class OwnerForwardingConfig {
    /** The routes that change one key, and so may be passed to the key's owner */
    var routes: List<KeyedRoute> = emptyList()

    /** The stream a key is saved in, which is the same for every topic */
    var streamOfKey: (String) -> String = { it }

    var ownership: Ownership = SoleOwner

    /** Where to find a stream's owner. Without them, nothing is forwarded. */
    var owners: StreamOwners? = null

    var forwarder: HttpRequestForwarder = HttpRequestForwarder()
}

/**
 * Passes a request that changes one key to the node that owns the key's stream, so its saves are
 * made there, rather than each sent there in turn. A checkout makes a dozen saves to its cart's
 * stream, so that's one hop where there were several. Everything else is handled where it lands:
 * reads, which the shared store answers, requests marked as forwarded already, so there's at most
 * one hop, and requests about a key this node owns, or one with no owner recorded. A request whose
 * owner can't be reached is handled here too, since it never got there, and `saving` still sends
 * each save to its owner. One that may have reached the owner but got no answer back can't be, so
 * it answers 503, and the client can try again.
 *
 * It reads the request's body before routing does, so the application must install `DoubleReceive`
 * for a request that isn't forwarded to be read again.
 */
val OwnerForwarding = createApplicationPlugin("OwnerForwarding", ::OwnerForwardingConfig) {
    val routes = pluginConfig.routes
    val streamOfKey = pluginConfig.streamOfKey
    val ownership = pluginConfig.ownership
    val owners = pluginConfig.owners
    val forwarder = pluginConfig.forwarder

    onCall { call ->
        val request = call.request
        if (owners == null || request.headers.contains(HttpRequestForwarder.FORWARDED)) {
            return@onCall
        }
        val key = routes.firstNotNullOfOrNull { route -> route.keyOf(request.httpMethod, request.path()) } ?: return@onCall
        val stream = streamOfKey(key)
        if (ownership.owns(stream)) {
            return@onCall
        }
        val owner = owners.ownerOf(stream) ?: return@onCall
        val headers = COPIED_HEADERS.mapNotNull { name -> request.headers[name]?.let { value -> name to value } }.toMap()
        val answer = forwarder.forward(
            address = owner,
            method = request.httpMethod.value,
            pathAndQuery = request.uri,
            headers = headers,
            body = call.receive<ByteArray>()
        )
        when (answer) {
            is ForwardAnswer.Answered ->
                call.respondBytes(answer.body, answer.contentType?.let(ContentType::parse), HttpStatusCode.fromValue(answer.status))
            ForwardAnswer.Unreachable -> owners.forget(stream)
            ForwardAnswer.AnswerLost -> call.respond(HttpStatusCode.ServiceUnavailable)
        }
    }
}

/** What a route reads from a request's headers, besides its body */
private val COPIED_HEADERS = listOf(HttpHeaders.AcceptLanguage, HttpHeaders.ContentType)
