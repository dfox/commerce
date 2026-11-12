package io.dfox.commerce.infrastructure.cluster

import io.ktor.http.*
import io.ktor.server.request.*
import io.ktor.server.response.*
import io.ktor.server.routing.*

/**
 * Where other nodes send requests about the entities this node owns, as [HttpNodeTransport] sends
 * them. Like `/admin`, it has no authentication, so it must only be reachable by the other nodes.
 */
fun Route.nodeRoutes(requests: NodeRequests) {
    post("/internal/{path...}") {
        val path = call.parameters.getAll("path").orEmpty().joinToString("/")
        when (val answer = requests.answer(path, call.receive<ByteArray>())) {
            is NodeAnswer.Done -> call.respondBytes(answer.body, ContentType.Application.OctetStream, HttpStatusCode.OK)
            is NodeAnswer.Refused -> call.respondBytes(answer.body, ContentType.Application.OctetStream, HttpStatusCode.Conflict)
            NodeAnswer.NotOwner -> call.respond(MISDIRECTED)
            null -> call.respond(HttpStatusCode.NotFound)
        }
    }
}

/** The request was for a node that doesn't own what it's about */
private val MISDIRECTED = HttpStatusCode(421, "Misdirected Request")
