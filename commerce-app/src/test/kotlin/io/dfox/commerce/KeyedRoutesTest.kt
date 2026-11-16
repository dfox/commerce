package io.dfox.commerce

import io.dfox.commerce.http.configureRouting
import io.dfox.commerce.http.configureSerialization
import io.dfox.commerce.infrastructure.TestServers
import io.ktor.server.application.*
import io.ktor.server.routing.*
import io.ktor.server.testing.*
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The table of routes that a node passes to a key's owner, against the routes the server has */
class KeyedRoutesTest {

    private val servers = TestServers()

    @AfterTest
    fun close() = servers.close()

    @Test
    fun testEveryKeyedRouteIsARouteTheServerHas() = testApplication {
        val dependencies = servers.dependencies()
        var routes = emptySet<Pair<String, String>>()
        application {
            configureSerialization()
            configureRouting(
                cartService = dependencies.cartService,
                checkoutService = dependencies.checkoutService,
                adminService = dependencies.adminService,
                returnService = dependencies.returnService,
                deadLetterService = dependencies.deadLetterService,
                entityHistoryService = dependencies.entityHistoryService,
                eventFeed = dependencies.eventFeed
            )
            routes = plugin(RoutingRoot).getAllRoutes().mapNotNull { route ->
                (route.selector as? HttpMethodRouteSelector)?.let { selector -> selector.method.value to route.parent.toString() }
            }.toSet()
        }
        startApplication()

        // A route that's renamed or removed would otherwise just stop being forwarded
        val missing = KeyedRoutes.all.map { route -> route.method.value to route.path }.filterNot { it in routes }
        assertEquals(emptyList(), missing)
    }
}
