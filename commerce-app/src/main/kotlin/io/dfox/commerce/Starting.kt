package io.dfox.commerce

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.response.*

/**
 * Answers every request with 503 until [started] says otherwise, as a node does from when its
 * server starts until its aggregates and sales report run. A request answered before then would
 * fail part way, such as one reading sales that aren't being counted yet. A 503 says to try again,
 * so the balancer tries another node for a read, and a client waits as Retry-After says.
 */
fun Application.refuseUntilStarted(started: () -> Boolean) {
    val _ = install(
        createApplicationPlugin("RefuseUntilStarted") {
            onCall { call ->
                if (!started()) {
                    call.response.header(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                    call.respond(HttpStatusCode.ServiceUnavailable)
                }
            }
        }
    )
}

// About how long the rest of a start takes, once a node's server answers
private const val RETRY_AFTER_SECONDS = 5
