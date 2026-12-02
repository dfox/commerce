package io.dfox.commerce

import io.ktor.http.*
import io.ktor.server.application.*
import io.ktor.server.request.*
import io.ktor.server.response.*

/**
 * Answers every request with 503 until [started] says otherwise, as a node does from when its
 * server starts until its aggregates and sales report run. A request answered before then would
 * fail part way, such as one reading sales that aren't being counted yet. A 503 says to try again,
 * so the balancer tries another node for a read, and a client waits as Retry-After says.
 *
 * A browser loading a page gets the page that says the shop is starting, which reloads itself.
 * When every node is starting, the balancer passes on the last one's answer, and an empty one
 * would leave the browser showing a blank page that never reloads.
 *
 * @param started whether the node has started
 * @throws IllegalStateException if the page is missing, since it's part of the build
 */
fun Application.refuseUntilStarted(started: () -> Boolean) {
    val page = Application::class.java.getResourceAsStream(STARTING_PAGE)?.use { it.readBytes() }
        ?: throw IllegalStateException("$STARTING_PAGE isn't on the classpath")

    val _ = install(
        createApplicationPlugin("RefuseUntilStarted") {
            onCall { call ->
                if (!started()) {
                    call.response.header(HttpHeaders.RetryAfter, RETRY_AFTER_SECONDS)
                    if (call.wantsPage()) {
                        call.respondBytes(
                            page,
                            ContentType.Text.Html.withCharset(Charsets.UTF_8),
                            HttpStatusCode.ServiceUnavailable
                        )
                    }
                    else {
                        call.respond(HttpStatusCode.ServiceUnavailable)
                    }
                }
            }
        }
    )
}

/**
 * Whether the request is for a page, as a browser's is, which names HTML. A `fetch` from the shop
 * accepts any type without naming one, so it gets an empty 503, which it reports as an error.
 */
private fun ApplicationCall.wantsPage(): Boolean =
    request.acceptItems().any { item -> item.value.equals(ContentType.Text.Html.toString(), ignoreCase = true) }

// About how long the rest of a start takes, once a node's server answers
private const val RETRY_AFTER_SECONDS = 5

// Copied from cluster/ by the build, so it's the same page the balancer shows
private const val STARTING_PAGE = "/pages/unavailable.html"
