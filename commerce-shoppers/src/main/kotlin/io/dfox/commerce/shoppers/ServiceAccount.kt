package io.dfox.commerce.shoppers

import io.dfox.commerce.http.commerceObjectMapper
import io.ktor.client.HttpClient
import io.ktor.client.request.forms.submitForm
import io.ktor.client.statement.bodyAsText
import io.ktor.http.isSuccess
import io.ktor.http.parameters
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/**
 * The simulated admin's account in the realm, which isn't a person, so it gets its token with the
 * client credentials grant rather than a sign-in form. The token is kept until shortly before it
 * expires, and then a new one is asked for.
 *
 * @param client what asks the realm for tokens
 * @param realmUrl the realm, such as `http://localhost:8180/realms/commerce`
 * @param clientId the service account's client
 * @param clientSecret what proves the simulation is that client
 */
class ServiceAccount(
    private val client: HttpClient,
    private val realmUrl: String,
    private val clientId: String = CLIENT_ID,
    private val clientSecret: String = CLIENT_SECRET
) {
    private val lock = Mutex()

    /** The token, and when to stop using it, or null before the first */
    private var current: Pair<String, TimeMark>? = null

    /**
     * The service account's access token, which the shop takes as an admin's.
     *
     * @return the token, or null if the realm couldn't give one, so the admin's requests go
     * without and are refused, which the report counts
     */
    suspend fun token(): String? = lock.withLock {
        current?.takeIf { (_, renewAt) -> renewAt.hasNotPassedNow() }?.first ?: fetch()?.also { current = it }?.first
    }

    /** A new token from the realm, and when to stop using it, or null if the realm didn't give one */
    private suspend fun fetch(): Pair<String, TimeMark>? =
        try {
            val response = client.submitForm(
                url = "$realmUrl/protocol/openid-connect/token",
                formParameters = parameters {
                    append("grant_type", "client_credentials")
                    append("client_id", clientId)
                    append("client_secret", clientSecret)
                }
            )
            val answer = response.takeIf { it.status.isSuccess() }?.let { commerceObjectMapper.readTree(it.bodyAsText()) }
            val token = answer?.get("access_token")?.asText()
            val expiresIn = answer?.get("expires_in")?.asLong()?.seconds
            if (token == null || expiresIn == null) null else token to TimeSource.Monotonic.markNow() + expiresIn - RENEW_BEFORE
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private companion object {
        /** The client in keycloak/commerce-realm.json */
        const val CLIENT_ID = "commerce-shoppers"

        /** Its secret, which the realm file holds too, since it's only for running on this machine */
        const val CLIENT_SECRET = "commerce-shoppers-secret"

        // So a request never leaves with a token that expires on its way
        val RENEW_BEFORE = 30.seconds
    }
}
