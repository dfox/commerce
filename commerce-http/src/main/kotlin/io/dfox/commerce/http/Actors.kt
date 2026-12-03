package io.dfox.commerce.http

import io.dfox.commerce.service.Actor
import io.ktor.server.application.*
import io.ktor.server.auth.principal
import io.ktor.server.routing.Route
import kotlinx.coroutines.withContext

/**
 * Handles every request under this route as its [Actor], so that what it saves says who it was for:
 * the admin, for one of the admin's routes, or else the shopper whose session it is, or a visitor
 * with none. It runs as the request is handled, after each route has checked who's asking, so it
 * finds an admin who signed in with a bearer token as well as one with a session.
 */
internal fun Route.actAsCaller() {
    val _ = install(ActingAsCaller)
}

/** Runs the rest of each request in the coroutine context of the [Actor] that made it */
private val ActingAsCaller = createRouteScopedPlugin("ActingAsCaller") {
    on(CallHandled) { call, proceed ->
        val actor = call.principal<Admin>()?.let { admin -> Actor.Admin(admin.subject) }
            ?: call.sessionShopper()?.let(Actor::Shopper)
            ?: Actor.Visitor
        withContext(actor) { proceed() }
    }
}

/**
 * Wraps the handling of a call, once the route's plugins, such as authentication, have run, as
 * Ktor's own hooks only run before or after it
 */
private object CallHandled : Hook<suspend (ApplicationCall, suspend () -> Unit) -> Unit> {
    override fun install(pipeline: ApplicationCallPipeline, handler: suspend (ApplicationCall, suspend () -> Unit) -> Unit) {
        pipeline.intercept(ApplicationCallPipeline.Call) { handler(call) { proceed() } }
    }
}
