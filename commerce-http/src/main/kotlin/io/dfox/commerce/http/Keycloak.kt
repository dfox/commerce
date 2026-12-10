package io.dfox.commerce.http

import com.auth0.jwk.JwkException
import com.auth0.jwk.JwkProvider
import com.auth0.jwk.JwkProviderBuilder
import com.auth0.jwk.NetworkException
import com.auth0.jwt.JWT
import com.auth0.jwt.algorithms.Algorithm
import com.auth0.jwt.exceptions.JWTVerificationException
import com.auth0.jwt.interfaces.DecodedJWT
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.ktor.client.HttpClient
import io.ktor.client.engine.java.Java
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.URLBuilder
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import java.io.IOException
import java.net.URI
import java.security.interfaces.RSAPublicKey
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The Keycloak realm that people sign in to. The server sends a browser to it to sign in, swaps the
 * code it comes back with for the person's ID token, and checks every token against the realm's
 * keys, so only the realm could have made one. Nothing else in the server knows it's Keycloak.
 *
 * @property realmUrl the realm's address, such as `http://localhost:8180/realms/commerce`, which is
 * also the issuer its tokens name
 * @property clientId the client the server signs people in as, which its ID tokens are for
 * @param clientSecret what proves the server is that client
 * @param client what asks the realm for tokens
 * @param keys the realm's public keys, by their IDs
 */
class Keycloak internal constructor(
    val realmUrl: String,
    val clientId: String,
    private val clientSecret: String,
    private val client: HttpClient,
    private val keys: JwkProvider
) : AutoCloseable {

    /**
     * A realm reached over HTTP, whose keys are fetched when a token first needs one and then kept.
     *
     * @param realmUrl the realm's address, which is also the issuer its tokens name
     * @param clientId the client the server signs people in as
     * @param clientSecret what proves the server is that client
     */
    constructor(realmUrl: String, clientId: String, clientSecret: String) : this(
        realmUrl = realmUrl,
        clientId = clientId,
        clientSecret = clientSecret,
        client = HttpClient(Java) { expectSuccess = false },
        // The realm changes its keys rarely, so they're kept, and an unknown key ID can't make
        // the server ask the realm over and over
        keys = JwkProviderBuilder(URI("$realmUrl/protocol/openid-connect/certs").toURL())
            .cached(KEYS_KEPT, KEYS_KEPT_FOR_HOURS, TimeUnit.HOURS)
            .rateLimited(KEY_FETCHES_PER_MINUTE, 1, TimeUnit.MINUTES)
            .build()
    )

    /**
     * Where to send a browser to sign in. The realm sends it back to [redirectUri] with a code,
     * and with [state], which the server checks is the one it gave this browser.
     *
     * @param redirectUri where the realm sends the browser back to
     * @param state what ties the answer to this browser's sign-in
     * @param nonce what the ID token must carry, so a token from another sign-in can't be used
     * @param challenge the hash of the verifier that swapping the code needs, so a code that leaks
     * on its way back is no use to anyone else
     * @return the address
     */
    internal fun signInUrl(redirectUri: String, state: String, nonce: String, challenge: String): String =
        URLBuilder("$realmUrl/protocol/openid-connect/auth").apply {
            parameters.append("client_id", clientId)
            parameters.append("response_type", "code")
            parameters.append("scope", "openid")
            parameters.append("redirect_uri", redirectUri)
            parameters.append("state", state)
            parameters.append("nonce", nonce)
            parameters.append("code_challenge", challenge)
            parameters.append("code_challenge_method", "S256")
        }.buildString()

    /**
     * Where to send a browser to sign out of the realm too, which it then sends back to
     * [redirectUri]. Without the ID token, which the server doesn't keep, the realm asks the person
     * whether they mean to sign out.
     *
     * @param redirectUri where the realm sends the browser after signing out
     * @return the address
     */
    internal fun signOutUrl(redirectUri: String): String =
        URLBuilder("$realmUrl/protocol/openid-connect/logout").apply {
            parameters.append("client_id", clientId)
            parameters.append("post_logout_redirect_uri", redirectUri)
        }.buildString()

    /**
     * Swaps the code that a browser came back with for the person's ID token, and reads who they
     * are from it.
     *
     * @param code the code the realm gave the browser
     * @param redirectUri where the realm sent the browser, which must be where [signInUrl] asked it to
     * @param verifier the verifier whose hash [signInUrl] sent
     * @param nonce the nonce [signInUrl] sent
     * @return who signed in, or why they couldn't be
     */
    internal suspend fun signIn(code: String, redirectUri: String, verifier: String, nonce: String): Result<SignedIn, SignInFailed> {
        val answer = try {
            val response = client.submitForm(
                url = "$realmUrl/protocol/openid-connect/token",
                formParameters = parameters {
                    append("grant_type", "authorization_code")
                    append("code", code)
                    append("redirect_uri", redirectUri)
                    append("code_verifier", verifier)
                    append("client_id", clientId)
                    append("client_secret", clientSecret)
                }
            )
            if (!response.status.isSuccess()) {
                return Err(SignInFailed.CodeRefused(response.status.value))
            }
            commerceObjectMapper.readTree(response.bodyAsText())
        } catch (_: IOException) {
            return Err(SignInFailed.Unreachable)
        }
        val token = answer?.get("id_token")?.asText() ?: return Err(SignInFailed.InvalidToken)
        val verified = try {
            verified(token, ID_TOKEN)
        } catch (_: NetworkException) {
            return Err(SignInFailed.Unreachable)
        }
        val decoded = verified?.takeIf { it.getClaim("nonce").asString() == nonce }
            ?: return Err(SignInFailed.InvalidToken)
        return Ok(SignedIn(decoded.subject, rolesOf(decoded)))
    }

    /**
     * Reads who a bearer token is for, such as the simulated admin's service account's.
     *
     * @param token the access token
     * @return who it's for, or null if the realm didn't make it for this server, it has expired, or
     * the realm's keys can't be fetched to check it
     */
    internal suspend fun bearer(token: String): SignedIn? {
        val decoded = try {
            verified(token, ACCESS_TOKEN)
        } catch (_: NetworkException) {
            null
        }
        return decoded?.let { SignedIn(it.subject, rolesOf(it)) }
    }

    /**
     * Stops asking the realm for anything.
     */
    override fun close() {
        client.close()
    }

    /**
     * [token], if the realm signed it for this client as a token of [type] and it hasn't expired. A
     * key that can't be fetched is thrown as a [NetworkException], since the token may be fine.
     */
    private suspend fun verified(token: String, type: String): DecodedJWT? =
        try {
            val keyId = JWT.decode(token).keyId
            // A key that isn't kept yet is fetched from the realm, which blocks until it answers
            val key = withContext(Dispatchers.IO) { keys.get(keyId) }.publicKey as? RSAPublicKey ?: return null
            JWT.require(Algorithm.RSA256(key, null))
                .withIssuer(realmUrl)
                .withAudience(clientId)
                .withClaim("typ", type)
                .acceptLeeway(CLOCK_LEEWAY_SECONDS)
                .build()
                .verify(token)
        } catch (e: NetworkException) {
            throw e
        } catch (_: JWTVerificationException) {
            null
        } catch (_: JwkException) {
            null
        }

    /** The realm's roles that [token] says its person has, which the realm file puts in `roles` */
    private fun rolesOf(token: DecodedJWT): Set<String> =
        token.getClaim("roles").asList(String::class.java).orEmpty().toSet()

    private companion object {
        /** What Keycloak calls an ID token in its `typ` claim */
        const val ID_TOKEN = "ID"

        /** What Keycloak calls an access token in its `typ` claim */
        const val ACCESS_TOKEN = "Bearer"

        const val KEYS_KEPT = 10L
        const val KEYS_KEPT_FOR_HOURS = 24L
        const val KEY_FETCHES_PER_MINUTE = 10L

        // The realm's clock and the server's can differ a little
        const val CLOCK_LEEWAY_SECONDS = 30L
    }
}

/**
 * Someone the realm signed in.
 *
 * @property subject their ID in the realm, which never changes
 * @property roles the realm's roles they have
 */
internal data class SignedIn(val subject: String, val roles: Set<String>) {
    /** Whether they may use the admin page */
    val isAdmin: Boolean
        get() = ADMIN_ROLE in roles

    private companion object {
        /** The realm's role for admins */
        const val ADMIN_ROLE = "admin"
    }
}

/** Why a sign-in failed */
internal sealed interface SignInFailed {
    /**
     * The realm wouldn't swap the code, such as one that was used already or has expired.
     *
     * @property status the status it answered with
     */
    data class CodeRefused(val status: Int) : SignInFailed

    /** The realm couldn't be reached */
    data object Unreachable : SignInFailed

    /** The realm's answer had no ID token, or one it didn't sign for this sign-in */
    data object InvalidToken : SignInFailed
}
