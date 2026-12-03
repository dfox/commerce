package io.dfox.commerce.http

import io.dfox.commerce.dependencies
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.seeded
import io.dfox.commerce.shoppers.ServiceAccount
import io.ktor.client.HttpClient
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.get
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Signing in on Keycloak itself, in a container, from the realm file that `compose.yaml` runs, as
 * the only test that does. Every other test seals its sessions with a test key, so this is what
 * shows that the realm, the server's flow and the tokens agree.
 */
class SignInOnKeycloakTest {

    private val servers = TestServers()

    // Keycloak can take a minute to start while other test classes start their servers, so it's
    // started here, before a test's own time limit, as TestServers starts the others
    init {
        val _ = KeycloakTestServer.realmUrl
    }

    @AfterTest
    fun closeServers() = servers.close()

    // The address the realm file lets Keycloak send browsers back to. The test host doesn't
    // listen on it: the test takes the callback from Keycloak's answer and asks the shop for it.
    private val shopUrl = "http://localhost:8080"

    private fun signInTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        val dependencies = servers.dependencies().seeded()
        application {
            configureSerialization()
            configureRouting(
                cartService = dependencies.cartService,
                checkoutService = dependencies.checkoutService,
                adminService = dependencies.adminService,
                returnService = dependencies.returnService,
                deadLetterService = dependencies.deadLetterService,
                entityHistoryService = dependencies.entityHistoryService,
                recordService = dependencies.recordService,
                photoService = dependencies.photoService,
                showcaseService = dependencies.showcaseService,
                productFamilyService = dependencies.productFamilyService,
                eventFeed = dependencies.eventFeed,
                sessionKey = testSessionKey,
                keycloak = Keycloak(KeycloakTestServer.realmUrl, "commerce", "commerce-client-secret"),
                shopUrl = shopUrl
            )
        }
        block()
    }

    /** A browser that keeps cookies and shows each redirect rather than following it */
    private fun ApplicationTestBuilder.browser(): HttpClient =
        createClient {
            followRedirects = false
            install(HttpCookies)
        }

    /** Where [response] sends the browser */
    private fun HttpResponse.location(): String {
        assertEquals(HttpStatusCode.Found, status)
        return assertNotNull(headers[HttpHeaders.Location])
    }

    /**
     * Signs in with [browser], from `/auth/sign-in?to=…` or wherever [start] sends it, on Keycloak's
     * form as [username], whose password is their name in the realm file, and gives where the shop
     * sends the browser afterwards
     */
    private suspend fun signIn(browser: HttpClient, start: String, username: String): String {
        val signIn = browser.get(start).location().let { if (it.startsWith("/auth/sign-in")) browser.get(it).location() else it }
        val callback = KeycloakTestServer.signIn(signIn, username, password = username)
        assertTrue(callback.toString().startsWith("$shopUrl/auth/callback"), callback.toString())
        return browser.get("${callback.rawPath}?${callback.rawQuery}").location()
    }

    /** Two products the seeded shop has in stock */
    private suspend fun ApplicationTestBuilder.twoProducts(): List<String> =
        commerceObjectMapper.readTree(client.get("/products").bodyAsText())["items"]
            .filter { it["available"].asInt() > 0 }
            .map { it["id"].asText() }
            .take(2)

    /** Makes the browser's cart, as its first item does, with one of [productId] */
    private suspend fun HttpClient.fillCart(productId: String) {
        assertEquals(HttpStatusCode.OK, post("/cart").status)
        val added = post("/cart/items") {
            contentType(ContentType.Application.Json)
            setBody("""{"productId":"$productId","quantity":1}""")
        }
        assertEquals(HttpStatusCode.OK, added.status)
    }

    /** The IDs of the products in the browser's cart */
    private suspend fun HttpClient.cartProducts(): Set<String> =
        commerceObjectMapper.readTree(get("/cart").bodyAsText())["items"].map { it["productId"].asText() }.toSet()

    @Test
    fun `an admin signs in on Keycloak, uses the admin's routes, and signs out`() = signInTest {
        val browser = browser()

        assertEquals("/admin", signIn(browser, "/admin", username = "admin"))
        assertEquals(HttpStatusCode.OK, browser.get("/admin/subscriptions").status)

        val signOut = browser.post("/auth/sign-out").location()
        assertTrue(signOut.startsWith("${KeycloakTestServer.realmUrl}/protocol/openid-connect/logout"), signOut)
        assertEquals(HttpStatusCode.Unauthorized, browser.get("/admin/subscriptions").status)
    }

    @Test
    fun `a shopper's carts from two browsers move to their account and are merged`() = signInTest {
        val (first, second) = twoProducts()
        val laptop = browser()
        val phone = browser()
        laptop.fillCart(first)
        phone.fillCart(second)

        assertEquals("/cart", signIn(laptop, "/auth/sign-in?to=%2Fcart", username = "shopper"))
        assertEquals(setOf(first), laptop.cartProducts())
        assertEquals("""{"signedIn":true}""", laptop.get("/auth/session").bodyAsText())

        // The account has a cart now, so the phone's waits, and is merged when it's next read
        assertEquals("/cart", signIn(phone, "/auth/sign-in?to=%2Fcart", username = "shopper"))
        assertEquals(setOf(first, second), phone.cartProducts())
        assertEquals(setOf(first, second), laptop.cartProducts())

        val _ = phone.post("/auth/sign-out").location()
        assertEquals(HttpStatusCode.NotFound, phone.get("/cart").status)
    }

    @Test
    fun `the simulated admin's service account gets a token that the admin's routes take`() = signInTest {
        val token = HttpClient().use { realm -> ServiceAccount(realm, KeycloakTestServer.realmUrl).token() }

        assertEquals(HttpStatusCode.OK, client.get("/admin/subscriptions") { bearerAuth(assertNotNull(token)) }.status)
    }
}
