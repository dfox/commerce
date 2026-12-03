package io.dfox.commerce.http

import com.auth0.jwk.Jwk
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.SigningKeyNotFoundException
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.service.now
import io.ktor.client.HttpClient
import io.ktor.client.engine.HttpClientEngine
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.Url
import io.ktor.http.encodeCookieValue
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import java.security.KeyPairGenerator
import java.security.interfaces.RSAPrivateKey
import java.security.interfaces.RSAPublicKey
import java.util.Base64
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.time.toJavaInstant

/** The key that tests' sessions are sealed with */
val testSessionKey: SessionKey =
    checkNotNull(SessionKey.parse(Base64.getEncoder().encodeToString(ByteArray(SessionKey.MIN_BYTES) { it.toByte() })))

/**
 * A Cookie header holding a shopper's session, sealed with [testSessionKey] as the server seals one.
 *
 * @param shopperId the shopper
 * @param expiresAt when the session stops working
 * @param signedIn whether they signed in, rather than being an anonymous shopper
 * @return the header's value
 */
fun shopperCookie(shopperId: ShopperId, expiresAt: Instant, signedIn: Boolean = false): String =
    "$SHOPPER_SESSION=${sealed(ShopperSessionSerializer.serialize(ShopperSession(shopperId, expiresAt, signedIn)))}"

/**
 * A Cookie header holding an admin's session, sealed with [testSessionKey] as signing in seals one.
 *
 * @param signedInAt when the admin signed in
 * @param expiresAt when the session stops working
 * @param subject the admin's ID in the realm
 * @return the header's value
 */
fun adminCookie(signedInAt: Instant = now(), expiresAt: Instant = signedInAt + ADMIN_IDLE, subject: String = TestRealm.ADMIN): String =
    "$ADMIN_SESSION=${sealed(AdminSessionSerializer.serialize(AdminSession(subject, signedInAt, expiresAt)))}"

/**
 * Keeps an admin's session, sealed with [testSessionKey], in a client's cookies, as a signed-in
 * admin's browser does, beside whatever cookies the shop sets.
 *
 * @param url the shop the cookie is for
 */
fun HttpCookies.Config.signedInAsAdmin(url: String = "http://localhost") {
    default {
        val value = adminCookie().substringAfter('=')
        addCookie(Url(url), Cookie(ADMIN_SESSION, value, encoding = CookieEncoding.RAW, path = "/"))
    }
}

/** [text] sealed with [testSessionKey], as a cookie's value */
private fun sealed(text: String): String =
    encodeCookieValue(
        SessionTransportTransformerEncrypt(testSessionKey.encryption, testSessionKey.signing).transformWrite(text),
        CookieEncoding.URI_ENCODING
    )

/**
 * A realm that exists only in tests, whose tokens are signed with a key made for the run. It
 * answers no requests unless a test gives it an engine that does.
 */
object TestRealm {
    /** The realm's address, which no server answers */
    const val URL = "http://keycloak.test/realms/commerce"

    /** The client the server signs people in as */
    const val CLIENT_ID = "commerce"

    /** What proves the server is that client */
    const val CLIENT_SECRET = "test-secret"

    /** The admin's ID in the realm, which is a UUID, as Keycloak's are */
    const val ADMIN = "5f0c3b7e-6a52-4f1c-9a4e-0d2f5c1b7a10"

    /** A shopper's ID in the realm */
    const val SHOPPER = "8d3a2e61-1b47-4c0e-b6f9-2a7c4e9d0b35"

    /** The ID of the key the realm signs its tokens with */
    const val KEY_ID = "test-key"

    private val keyPair = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()

    /** The key the realm signs its tokens with */
    val signingKey: RSAPrivateKey = keyPair.private as RSAPrivateKey

    /** The realm's one key, as its key set would give it */
    private val keys = JwkProvider { keyId ->
        if (keyId != KEY_ID) {
            throw SigningKeyNotFoundException("No key $keyId", null)
        }
        val public = keyPair.public as RSAPublicKey
        val encoder = Base64.getUrlEncoder().withoutPadding()
        Jwk.fromValues(
            mapOf(
                "kid" to KEY_ID,
                "kty" to "RSA",
                "alg" to "RS256",
                "use" to "sig",
                "n" to encoder.encodeToString(public.modulus.toByteArray().dropWhile { it == 0.toByte() }.toByteArray()),
                "e" to encoder.encodeToString(public.publicExponent.toByteArray())
            )
        )
    }

    /**
     * The realm, asked for tokens through [engine].
     *
     * @param engine what answers the server's requests to the realm, which by default fails any test
     * that makes one
     * @return the realm
     */
    fun keycloak(engine: HttpClientEngine = MockEngine { error("The test realm wasn't told how to answer ${it.url}") }): Keycloak =
        Keycloak(URL, CLIENT_ID, CLIENT_SECRET, HttpClient(engine) { expectSuccess = false }, keys)

    /**
     * A token the realm could have made.
     *
     * @param roles the realm's roles it gives
     * @param type `Bearer` for an access token or `ID` for an ID token, as Keycloak's `typ` says
     * @param subject who it's for
     * @param nonce the nonce an ID token carries, or null for none
     * @param audience who it's for
     * @param issuer who made it
     * @param expiresAt when it expires
     * @param key what signs it, which only the realm's own key passes
     * @param keyId the ID of the key it says signed it
     * @return the token
     */
    fun token(
        roles: List<String> = listOf("admin"),
        type: String = "Bearer",
        subject: String = ADMIN,
        nonce: String? = null,
        audience: String = CLIENT_ID,
        issuer: String = URL,
        expiresAt: Instant = now() + 5.minutes,
        key: RSAPrivateKey = signingKey,
        keyId: String = KEY_ID
    ): String =
        JWT.create()
            .withKeyId(keyId)
            .withIssuer(issuer)
            .withAudience(audience)
            .withSubject(subject)
            .withClaim("typ", type)
            .withClaim("roles", roles)
            .withClaim("nonce", nonce)
            .withExpiresAt(expiresAt.toJavaInstant())
            .sign(Algorithm.RSA256(null, key))
}
