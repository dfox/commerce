package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.shopper.CartNotWaiting
import io.dfox.commerce.service.MessagingStatus
import kotlin.uuid.Uuid
import io.ktor.http.Cookie
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.Cart
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Err
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.NetworkException
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.forms.FormDataContent
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.post
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsText
import io.ktor.http.CookieEncoding
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.Parameters
import io.ktor.http.Url
import io.ktor.http.decodeCookieValue
import io.ktor.http.headersOf
import io.ktor.http.parseServerSetCookieHeader
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.dfox.commerce.service.Actor
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.runBlocking
import io.mockk.coEvery
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.interfaces.RSAPrivateKey
import java.util.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** How admins sign in, and what `/admin` lets in, with the realm stood in for */
class SignInTest {

    private val services = MockedServices()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    /** The time the server's sessions are judged by, which a test can move on */
    private var now = at

    /** What the realm's token endpoint is sent, in order */
    private val tokenRequests = mutableListOf<Parameters>()

    /** How the realm's token endpoint answers, which each test sets */
    private var tokenAnswer: MockRequestHandleScope.(HttpRequestData) -> HttpResponseData = { error("Not asked for") }

    private val realm = TestRealm.keycloak(
        MockEngine { request ->
            tokenRequests.add((request.body as FormDataContent).formData)
            tokenAnswer(request)
        }
    )

    private fun signInTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        routesOn(services, clock = { now }, keycloak = realm)
        coEvery { services.adminService.findMessaging() } returns MessagingStatus(emptyList())
        block()
    }

    /** A browser that keeps cookies and shows each redirect rather than following it */
    private fun ApplicationTestBuilder.browser(): HttpClient =
        createClient {
            followRedirects = false
            install(HttpCookies)
        }

    /** A client that sends [cookie] with every request and shows each redirect */
    private fun ApplicationTestBuilder.sending(cookie: String): HttpClient =
        createClient {
            followRedirects = false
            defaultRequest { header(HttpHeaders.Cookie, cookie) }
        }

    /** A browser that keeps cookies, starting with [cookie], and shows each redirect */
    private fun ApplicationTestBuilder.browserWith(cookie: String): HttpClient =
        createClient {
            followRedirects = false
            install(HttpCookies) {
                default {
                    val (name, value) = cookie.split('=', limit = 2)
                    addCookie(Url("http://localhost"), Cookie(name, value, encoding = CookieEncoding.RAW, path = "/"))
                }
            }
        }

    /** The shopper's session that [response] set, unsealed, or null if it set none */
    private fun shopperSessionSetBy(response: HttpResponse): ShopperSession? =
        response.headers.getAll(HttpHeaders.SetCookie).orEmpty()
            .map { parseServerSetCookieHeader(it) }
            .firstOrNull { it.name == SHOPPER_SESSION && it.value.isNotEmpty() }
            ?.let { cookie ->
                val text = SessionTransportTransformerEncrypt(testSessionKey.encryption, testSessionKey.signing)
                    .transformRead(decodeCookieValue(cookie.value, CookieEncoding.URI_ENCODING))
                ShopperSessionSerializer.deserialize(assertNotNull(text))
            }

    /** Whether [response] cleared the cookie [name] */
    private fun clears(response: HttpResponse, name: String): Boolean =
        response.headers.getAll(HttpHeaders.SetCookie).orEmpty().map { parseServerSetCookieHeader(it) }.any { it.name == name && it.value.isEmpty() }

    /** Signs in as [subject] from the shop's [to], with [browser], and gives the callback's answer */
    private suspend fun signInFromShop(browser: HttpClient, subject: String = TestRealm.SHOPPER, to: String = "/cart"): HttpResponse {
        val signIn = startSignIn(browser, to)
        answerWith(TestRealm.token(type = "ID", roles = emptyList(), subject = subject, nonce = signIn.parameters["nonce"]))
        return browser.get("/auth/callback?code=c&state=${signIn.parameters["state"]}")
    }

    private val account = ShopperId(Uuid.parse(TestRealm.SHOPPER))

    /** The admin session that [response] set, unsealed, or null if it set none */
    private fun adminSessionSetBy(response: HttpResponse): AdminSession? =
        response.headers.getAll(HttpHeaders.SetCookie).orEmpty()
            .map { parseServerSetCookieHeader(it) }
            .firstOrNull { it.name == ADMIN_SESSION && it.value.isNotEmpty() }
            ?.let { cookie ->
                val text = SessionTransportTransformerEncrypt(testSessionKey.encryption, testSessionKey.signing)
                    .transformRead(decodeCookieValue(cookie.value, CookieEncoding.URI_ENCODING))
                AdminSessionSerializer.deserialize(assertNotNull(text))
            }

    /** Answers the token endpoint with [idToken], as the realm does */
    private fun answerWith(idToken: String?) {
        tokenAnswer = {
            respond(
                if (idToken == null) "{}" else """{"id_token":"$idToken","access_token":"unused"}""",
                headers = headersOf(HttpHeaders.ContentType, "application/json")
            )
        }
    }

    /** Starts signing in with [browser], and gives the realm's sign-in address it was sent to */
    private suspend fun startSignIn(browser: HttpClient, to: String = "/admin/log"): Url {
        val response = browser.get("/auth/sign-in") { url.parameters.append("to", to) }
        assertEquals(HttpStatusCode.Found, response.status)
        return Url(assertNotNull(response.headers[HttpHeaders.Location]))
    }

    @Test
    fun `an admin route refuses a request with no session or token`() = signInTest {
        val response = client.get("/admin/subscriptions")

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `an admin's session lets them in and starts its hour again`() = signInTest {
        val response = sending(adminCookie(signedInAt = at - 2.hours, expiresAt = at + 1.minutes)).get("/admin/subscriptions")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(AdminSession(TestRealm.ADMIN, at - 2.hours, at + 1.hours), adminSessionSetBy(response))
    }

    @Test
    fun `an admin's session is never renewed past eight hours after signing in`() = signInTest {
        val response = sending(adminCookie(signedInAt = at - 7.5.hours, expiresAt = at + 1.minutes)).get("/admin/subscriptions")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(at + 30.minutes, adminSessionSetBy(response)?.expiresAt)
    }

    @Test
    fun `an admin's session that ran out is refused`() = signInTest {
        val response = sending(adminCookie(signedInAt = at - 2.hours, expiresAt = at)).get("/admin/subscriptions")

        assertEquals(HttpStatusCode.Unauthorized, response.status)
    }

    @Test
    fun `the event log is only for admins`() = signInTest {
        assertEquals(HttpStatusCode.Unauthorized, client.get("/events").status)
    }

    @Test
    fun `a bearer token from the realm for someone with the admin role lets them in`() = signInTest {
        val response = client.get("/admin/subscriptions") { bearerAuth(TestRealm.token()) }

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `a bearer token is refused unless the realm signed it for an admin, for this server, as an access token that has not expired`() = signInTest {
        val otherKey = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair().private as RSAPrivateKey
        val refused = listOf(
            TestRealm.token(roles = emptyList()),
            TestRealm.token(audience = "another-client"),
            TestRealm.token(issuer = "http://keycloak.test/realms/another"),
            TestRealm.token(type = "ID"),
            TestRealm.token(expiresAt = at - 1.hours),
            TestRealm.token(key = otherKey),
            TestRealm.token(keyId = "another-key"),
            "not-a-token"
        )

        for (token in refused) {
            assertEquals(HttpStatusCode.Unauthorized, client.get("/admin/subscriptions") { bearerAuth(token) }.status, token)
        }
    }

    @Test
    fun `a token is refused when the realm's keys cannot be fetched`() = runBlocking {
        Keycloak("http://127.0.0.1:1/realms/commerce", TestRealm.CLIENT_ID, TestRealm.CLIENT_SECRET).use { keycloak ->
            assertNull(keycloak.bearer(TestRealm.token()))
        }
    }

    @Test
    fun `a sign-in is answered as the realm being unreachable when its keys cannot be fetched`() = runBlocking {
        val idToken = TestRealm.token(type = "ID", nonce = "nonce")
        val engine = MockEngine { respond("""{"id_token":"$idToken"}""", headers = headersOf(HttpHeaders.ContentType, "application/json")) }
        val unreachable = JwkProvider { throw NetworkException("Down", IOException("Down")) }
        Keycloak(TestRealm.URL, TestRealm.CLIENT_ID, TestRealm.CLIENT_SECRET, HttpClient(engine), unreachable).use { keycloak ->
            assertEquals(Err(SignInFailed.Unreachable), keycloak.signIn("c", "$SHOP_URL/auth/callback", "verifier", "nonce"))
        }
    }

    @Test
    fun `an admin page sends a browser with no session to sign in, and back to the page afterwards`() = signInTest {
        val response = sending("").get("/admin/log?kind=product&id=1")

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/auth/sign-in?to=%2Fadmin%2Flog%3Fkind%3Dproduct%26id%3D1", response.headers[HttpHeaders.Location])
    }

    @Test
    fun `an admin page is served to an admin, while an admin route under it is still answered by its route`() = signInTest {
        val admin = sending(adminCookie(signedInAt = at, expiresAt = at + 1.hours))

        assertTrue(admin.get("/admin").bodyAsText().contains("admin.js"))
        assertEquals("""{"subscriptions":[]}""", admin.get("/admin/subscriptions").bodyAsText())
    }

    @Test
    fun `signing in sends the browser to the realm with a state, a nonce and the hash of a verifier`() = signInTest {
        val signIn = startSignIn(browser())

        assertEquals("keycloak.test", signIn.host)
        assertEquals("/realms/commerce/protocol/openid-connect/auth", signIn.encodedPath)
        val parameters = signIn.parameters
        assertEquals(TestRealm.CLIENT_ID, parameters["client_id"])
        assertEquals("code", parameters["response_type"])
        assertEquals("openid", parameters["scope"])
        assertEquals("$SHOP_URL/auth/callback", parameters["redirect_uri"])
        assertEquals("S256", parameters["code_challenge_method"])
        assertNotNull(parameters["state"])
        assertNotNull(parameters["nonce"])
        assertNotNull(parameters["code_challenge"])
    }

    @Test
    fun `an admin who signs in is given a session and sent back to the page they asked for`() = signInTest {
        val browser = browser()
        val signIn = startSignIn(browser)
        answerWith(TestRealm.token(type = "ID", nonce = signIn.parameters["nonce"]))

        val response = browser.get("/auth/callback") {
            url.parameters.append("code", "the-code")
            url.parameters.append("state", assertNotNull(signIn.parameters["state"]))
        }

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/admin/log", response.headers[HttpHeaders.Location])
        assertEquals(AdminSession(TestRealm.ADMIN, at, at + 1.hours), adminSessionSetBy(response))
        // The code was swapped with the verifier whose hash the realm was sent
        val swap = tokenRequests.single()
        assertEquals("authorization_code", swap["grant_type"])
        assertEquals("the-code", swap["code"])
        assertEquals("$SHOP_URL/auth/callback", swap["redirect_uri"])
        assertEquals(TestRealm.CLIENT_ID, swap["client_id"])
        assertEquals(TestRealm.CLIENT_SECRET, swap["client_secret"])
        val hash = MessageDigest.getInstance("SHA-256").digest(assertNotNull(swap["code_verifier"]).toByteArray())
        assertEquals(signIn.parameters["code_challenge"], Base64.getUrlEncoder().withoutPadding().encodeToString(hash))
    }

    @Test
    fun `signing in can only send the browser back to a page on this site`() = signInTest {
        // Browsers drop tabs and line breaks from a URL, so a "/" then one of them then "/" goes elsewhere too
        val elsewhere = listOf(
            "https://elsewhere.test/",
            "//elsewhere.test/",
            "/\\elsewhere.test/",
            "/\t/elsewhere.test/",
            "/\t\\elsewhere.test/",
            "/\n/elsewhere.test/",
            "/\r/elsewhere.test/",
            "\t//elsewhere.test/"
        )
        for (to in elsewhere) {
            val browser = browser()
            val signIn = startSignIn(browser, to)
            answerWith(TestRealm.token(type = "ID", nonce = signIn.parameters["nonce"]))

            val response = browser.get("/auth/callback?code=c&state=${signIn.parameters["state"]}")

            assertEquals("/", response.headers[HttpHeaders.Location], to)
        }
    }

    @Test
    fun `an answer for a sign-in that ran out is refused, even if the browser kept its cookie`() = signInTest {
        val browser = browser()
        val signIn = startSignIn(browser)
        answerWith(TestRealm.token(type = "ID", nonce = signIn.parameters["nonce"]))
        now = at + 10.minutes

        val response = browser.get("/auth/callback?code=c&state=${signIn.parameters["state"]}")

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals(emptyList(), tokenRequests)
    }

    @Test
    fun `an answer for a sign-in this browser did not start is refused`() = signInTest {
        val browser = browser()
        val signIn = startSignIn(browser)
        answerWith(TestRealm.token(type = "ID", nonce = signIn.parameters["nonce"]))

        assertEquals(HttpStatusCode.BadRequest, browser.get("/auth/callback?code=c&state=another").status)
        // The attempt is forgotten once it's answered, so the right state can't be tried next
        assertEquals(HttpStatusCode.BadRequest, browser.get("/auth/callback?code=c&state=${signIn.parameters["state"]}").status)
        assertEquals(HttpStatusCode.BadRequest, browser().get("/auth/callback?code=c&state=${signIn.parameters["state"]}").status)
        assertEquals(HttpStatusCode.BadRequest, browser.get("/auth/callback?state=${signIn.parameters["state"]}").status)
        assertTrue(tokenRequests.isEmpty())
    }

    @Test
    fun `a sign-in whose code or ID token the realm would not stand by is refused`() = signInTest {
        val answers = listOf<(Url) -> Unit>(
            { tokenAnswer = { respond("", HttpStatusCode.BadRequest) } },
            { answerWith(null) },
            { answerWith(TestRealm.token(type = "ID", nonce = "another sign-in's")) },
            { signIn -> answerWith(TestRealm.token(type = "Bearer", nonce = signIn.parameters["nonce"])) }
        )

        for (answer in answers) {
            val browser = browser()
            val signIn = startSignIn(browser)
            answer(signIn)

            val response = browser.get("/auth/callback?code=c&state=${signIn.parameters["state"]}")

            assertEquals(HttpStatusCode.BadRequest, response.status)
            assertNull(adminSessionSetBy(response))
        }
    }

    @Test
    fun `a sign-in is answered 502 when the realm cannot be reached`() = signInTest {
        val browser = browser()
        val signIn = startSignIn(browser)
        tokenAnswer = { throw IOException("Connection refused") }

        assertEquals(HttpStatusCode.BadGateway, browser.get("/auth/callback?code=c&state=${signIn.parameters["state"]}").status)
    }

    @Test
    fun `someone without the admin role who signs in is not given a session`() = signInTest {
        val browser = browser()
        val signIn = startSignIn(browser)
        answerWith(TestRealm.token(type = "ID", roles = emptyList(), nonce = signIn.parameters["nonce"]))

        val response = browser.get("/auth/callback?code=c&state=${signIn.parameters["state"]}")

        assertEquals(HttpStatusCode.Forbidden, response.status)
        assertTrue(response.bodyAsText().contains("action=\"/auth/sign-out\""))
        assertNull(adminSessionSetBy(response))
    }

    @Test
    fun `signing out from another site's page is refused, and leaves the sessions as they were`() = signInTest {
        val admin = sending(adminCookie(signedInAt = at, expiresAt = at + 1.hours))
        val elsewhere = listOf(
            "Sec-Fetch-Site" to "cross-site",
            "Sec-Fetch-Site" to "same-site",
            HttpHeaders.Origin to "http://elsewhere.test"
        )
        for ((name, value) in elsewhere) {
            val response = admin.post("/auth/sign-out") { header(name, value) }

            assertEquals(HttpStatusCode.Forbidden, response.status, value)
            assertEquals(null, response.headers[HttpHeaders.SetCookie], value)
        }
    }

    @Test
    fun `signing out from the shop's own page is let through, whichever way the browser says so`() = signInTest {
        val admin = sending(adminCookie(signedInAt = at, expiresAt = at + 1.hours))
        for ((name, value) in listOf("Sec-Fetch-Site" to "same-origin", HttpHeaders.Origin to SHOP_URL)) {
            val response = admin.post("/auth/sign-out") { header(name, value) }

            assertEquals(HttpStatusCode.Found, response.status, value)
        }
    }

    @Test
    fun `signing out ends the admin's session and signs them out of the realm too`() = signInTest {
        val response = sending(adminCookie(signedInAt = at, expiresAt = at + 1.hours)).post("/auth/sign-out")

        assertEquals(HttpStatusCode.Found, response.status)
        val signOut = Url(assertNotNull(response.headers[HttpHeaders.Location]))
        assertEquals("/realms/commerce/protocol/openid-connect/logout", signOut.encodedPath)
        assertEquals(TestRealm.CLIENT_ID, signOut.parameters["client_id"])
        assertEquals("$SHOP_URL/", signOut.parameters["post_logout_redirect_uri"])
        val cleared = response.headers.getAll(HttpHeaders.SetCookie).orEmpty().map { parseServerSetCookieHeader(it) }.single { it.name == ADMIN_SESSION }
        assertEquals("", cleared.value)
    }

    @Test
    fun `a shopper who signs in from the shop has their cart moved to their account by the account and goes back to the page`() = signInTest {
        val anonymous = ShopperId.random()
        val movedBy = mutableListOf<Actor?>()
        coEvery { services.cartService.moveCart(anonymous, account) } coAnswers { movedBy.add(currentCoroutineContext()[Actor]); Ok(Unit) }

        val response = signInFromShop(browserWith(shopperCookie(anonymous, at + 1.hours)))

        assertEquals(HttpStatusCode.Found, response.status)
        assertEquals("/cart", response.headers[HttpHeaders.Location])
        assertEquals(ShopperSession(account, at + Cart.EXPIRES_AFTER, signedIn = true), shopperSessionSetBy(response))
        coVerifyCalled { services.cartService.moveCart(anonymous, account) }
        assertEquals(listOf<Actor?>(Actor.Shopper(account)), movedBy)
    }

    @Test
    fun `a visitor with no cart, a shopper signed in already, or one whose session is the account's, signs in without moving a cart`() = signInTest {
        val sessions = listOf(
            null,
            shopperCookie(ShopperId.random(), at + 1.hours, signedIn = true),
            shopperCookie(account, at + 1.hours)
        )

        for (cookie in sessions) {
            val response = signInFromShop(if (cookie == null) browser() else browserWith(cookie))

            assertEquals(ShopperSession(account, at + Cart.EXPIRES_AFTER, signedIn = true), shopperSessionSetBy(response))
        }
        coVerifyCalled(times = 0) { services.cartService.moveCart(any(), any()) }
    }

    @Test
    fun `an admin who signs in from the shop is signed in as a shopper, and gets no admin's session`() = signInTest {
        val response = signInFromShop(browser(), subject = TestRealm.ADMIN)

        assertEquals(ShopperId(Uuid.parse(TestRealm.ADMIN)), shopperSessionSetBy(response)?.shopperId)
        assertNull(adminSessionSetBy(response))
    }

    @Test
    fun `a sign-in whose cart changed while the shopper signed in is refused, and leaves them anonymous`() = signInTest {
        val refusals = listOf(
            CartServiceError.CartRefused(CartVersionConflict(CartId.random(), 2, 2)),
            CartServiceError.ShopperRefused(CartNotWaiting(CartId.random()))
        )

        for (refusal in refusals) {
            val anonymous = ShopperId.random()
            coEvery { services.cartService.moveCart(anonymous, account) } returns Err(refusal)

            val response = signInFromShop(browserWith(shopperCookie(anonymous, at + 1.hours)))

            assertEquals(HttpStatusCode.Conflict, response.status, refusal.toString())
            assertEquals(ShopperSession(anonymous, at + Cart.EXPIRES_AFTER), shopperSessionSetBy(response))
        }
    }

    @Test
    fun `the session says whether the shopper signed in`() = signInTest {
        val sessions = mapOf(
            null to false,
            shopperCookie(ShopperId.random(), at + 1.hours) to false,
            shopperCookie(ShopperId.random(), at + 1.hours, signedIn = true) to true
        )

        for ((cookie, signedIn) in sessions) {
            val response = (if (cookie == null) client else sending(cookie)).get("/auth/session")

            assertEquals("""{"signedIn":$signedIn}""", response.bodyAsText(), cookie)
        }
    }

    @Test
    fun `signing out ends a signed-in shopper's session, and keeps an anonymous one's, which an admin's browser may have`() = signInTest {
        val signedIn = sending(shopperCookie(account, at + 1.hours, signedIn = true)).post("/auth/sign-out")
        val anonymous = sending(shopperCookie(ShopperId.random(), at + 1.hours)).post("/auth/sign-out")

        assertTrue(clears(signedIn, SHOPPER_SESSION))
        assertTrue(!clears(anonymous, SHOPPER_SESSION))
    }
}
