package io.dfox.commerce.http

import com.github.michaelbull.result.getOrThrow
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.service.now
import io.ktor.server.application.*
import io.ktor.server.sessions.*
import io.ktor.util.AttributeKey
import java.util.Base64
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * The secret that seals session cookies, so that a browser can neither read nor change one, and
 * any node can open one that another sealed. It's made with [parse].
 *
 * @property encryption the key a session is encrypted with
 * @property signing the key a session is signed with
 */
class SessionKey private constructor(internal val encryption: ByteArray, internal val signing: ByteArray) {
    /** Reads keys */
    companion object {
        /** The fewest bytes a key may have, which is as many as each key made from it */
        const val MIN_BYTES = 32

        /**
         * Reads a key, such as the one in `COMMERCE_SESSION_KEY`, and makes from it the keys that
         * encrypt and sign, so that neither is used for both.
         *
         * @param base64 the key, in base64
         * @return the key, or null if [base64] isn't base64 or holds fewer than [MIN_BYTES] bytes
         */
        fun parse(base64: String): SessionKey? {
            val bytes = try {
                Base64.getDecoder().decode(base64.trim())
            } catch (_: IllegalArgumentException) {
                return null
            }
            return if (bytes.size < MIN_BYTES) null else SessionKey(derive(bytes, "encryption"), derive(bytes, "signing"))
        }

        /** A key of its own for [purpose], made from [secret] */
        private fun derive(secret: ByteArray, purpose: String): ByteArray =
            Mac.getInstance("HmacSHA256").run {
                init(SecretKeySpec(secret, "HmacSHA256"))
                doFinal(purpose.toByteArray())
            }
    }
}

/**
 * What a shopper's session cookie holds. The expiry is inside it, as well as on the cookie, since a
 * copied cookie would otherwise last for good.
 *
 * @property shopperId the shopper, who is the account's when they signed in
 * @property expiresAt when it stops working, unless it's used before then
 * @property signedIn whether they signed in, rather than being an anonymous shopper the server made
 */
internal data class ShopperSession(val shopperId: ShopperId, val expiresAt: Instant, val signedIn: Boolean = false)

/** Writes a session as text, before it's sealed */
internal object ShopperSessionSerializer : SessionSerializer<ShopperSession> {
    /**
     * Writes a session as the shopper's ID, its expiry in seconds, and whether they signed in.
     *
     * @param session the session
     * @return the text to seal
     */
    override fun serialize(session: ShopperSession): String =
        "${session.shopperId} ${session.expiresAt.epochSeconds} ${if (session.signedIn) SIGNED_IN else ANONYMOUS}"

    /**
     * Reads a session back, which only this serializer wrote, since a changed one fails its seal.
     *
     * @param text what [serialize] wrote
     * @return the session
     * @throws IllegalStateException if [text] isn't what [serialize] writes, which only a bug could cause
     */
    override fun deserialize(text: String): ShopperSession {
        val (id, expiresAt, kind) = text.split(' ').takeIf { it.size == 3 && it[2] in setOf(SIGNED_IN, ANONYMOUS) }
            ?: throw IllegalStateException("A sealed session isn't one this server wrote: $text")
        return ShopperSession(
            shopperId = ShopperId.of(id).getOrThrow { IllegalStateException("A sealed session names no shopper: $text") },
            expiresAt = Instant.fromEpochSeconds(
                expiresAt.toLongOrNull() ?: throw IllegalStateException("A sealed session has no expiry: $text")
            ),
            signedIn = kind == SIGNED_IN
        )
    }

    private const val SIGNED_IN = "signed-in"
    private const val ANONYMOUS = "anonymous"
}

/** The name of the shopper's session cookie */
internal const val SHOPPER_SESSION = "commerce-shopper"

/**
 * What an admin's session cookie holds. It's a cookie of its own, beside the shopper's, so signing
 * in to the admin page doesn't take a visitor's cart away. It lasts [ADMIN_IDLE] from its last use,
 * and never more than [ADMIN_LONGEST] from signing in, since it reaches everything and, being only
 * a cookie, can't be ended early.
 *
 * @property subject the admin's ID in the realm
 * @property signedInAt when they signed in
 * @property expiresAt when it stops working, unless it's used before then
 */
internal data class AdminSession(val subject: String, val signedInAt: Instant, val expiresAt: Instant)

/** Writes an admin's session as text, before it's sealed */
internal object AdminSessionSerializer : SessionSerializer<AdminSession> {
    /**
     * Writes a session as its times in seconds and then the admin's ID, which is last since the
     * realm chooses it.
     *
     * @param session the session
     * @return the text to seal
     */
    override fun serialize(session: AdminSession): String =
        "${session.signedInAt.epochSeconds} ${session.expiresAt.epochSeconds} ${session.subject}"

    /**
     * Reads a session back, which only this serializer wrote, since a changed one fails its seal.
     *
     * @param text what [serialize] wrote
     * @return the session
     * @throws IllegalStateException if [text] isn't what [serialize] writes, which only a bug could cause
     */
    override fun deserialize(text: String): AdminSession {
        val parts = text.split(' ', limit = 3)
        val (signedInAt, expiresAt) = parts.take(2).map { seconds ->
            Instant.fromEpochSeconds(seconds.toLongOrNull() ?: throw IllegalStateException("A sealed admin session has no times: $text"))
        }.takeIf { parts.size == 3 } ?: throw IllegalStateException("A sealed admin session isn't one this server wrote: $text")
        return AdminSession(subject = parts[2], signedInAt = signedInAt, expiresAt = expiresAt)
    }
}

/** The name of an admin's session cookie */
internal const val ADMIN_SESSION = "commerce-admin"

/** How long an admin's session lasts after its last use */
internal val ADMIN_IDLE = 1.hours

/** How long an admin's session lasts after signing in, however much it's used */
internal val ADMIN_LONGEST = 8.hours

/**
 * What the browser keeps while it's away signing in, so that the server can tell that the answer
 * it comes back with is for a sign-in that this browser started.
 *
 * @property state what the realm sends back with the code
 * @property nonce what the ID token must carry
 * @property verifier what swapping the code needs, whose hash the realm was sent
 * @property returnTo the page on this site to go back to once signed in
 * @property expiresAt when it stops working, which is inside it as well as on the cookie, since a
 * copied cookie would otherwise last for good
 */
internal data class SignInAttempt(
    val state: String,
    val nonce: String,
    val verifier: String,
    val returnTo: String,
    val expiresAt: Instant
)

/** Writes a sign-in attempt as text, before it's sealed */
internal object SignInAttemptSerializer : SessionSerializer<SignInAttempt> {
    /**
     * Writes an attempt as its values, with the page last, since it's the only one that can hold a
     * space.
     *
     * @param session the attempt
     * @return the text to seal
     */
    override fun serialize(session: SignInAttempt): String =
        "${session.state} ${session.nonce} ${session.verifier} ${session.expiresAt.epochSeconds} ${session.returnTo}"

    /**
     * Reads an attempt back, which only this serializer wrote, since a changed one fails its seal.
     *
     * @param text what [serialize] wrote
     * @return the attempt
     * @throws IllegalStateException if [text] isn't what [serialize] writes, which only a bug could cause
     */
    override fun deserialize(text: String): SignInAttempt {
        val parts = text.split(' ', limit = 5).takeIf { it.size == 5 }
            ?: throw IllegalStateException("A sealed sign-in isn't one this server wrote: $text")
        val expiresAt = parts[3].toLongOrNull()
            ?: throw IllegalStateException("A sealed sign-in has no expiry: $text")
        return SignInAttempt(
            state = parts[0],
            nonce = parts[1],
            verifier = parts[2],
            returnTo = parts[4],
            expiresAt = Instant.fromEpochSeconds(expiresAt)
        )
    }
}

/** The name of the cookie that holds a sign-in attempt */
internal const val SIGN_IN_ATTEMPT = "commerce-sign-in"

/** How long a browser has to sign in before its attempt is forgotten */
private val SIGN_IN_TIME = 10.minutes

/** The clock that sessions' expiries are judged by */
private val SessionClock = AttributeKey<() -> Instant>("SessionClock")

/**
 * Keeps each shopper's and admin's session, and a sign-in while the browser is away at the realm,
 * in cookies that [key] seals. They're only sent over HTTP, never to scripts, and not with another
 * site's requests, which stops them acting for the shopper or admin.
 *
 * @param key the secret that seals each cookie, which every node shares
 * @param clock the time, which tests set
 */
fun Application.configureSessions(key: SessionKey, clock: () -> Instant = ::now) {
    attributes.put(SessionClock, clock)
    install(Sessions) {
        cookie<ShopperSession>(SHOPPER_SESSION) {
            serializer = ShopperSessionSerializer
            transform(SessionTransportTransformerEncrypt(key.encryption, key.signing))
            cookie.path = "/"
            cookie.httpOnly = true
            cookie.maxAgeInSeconds = Cart.EXPIRES_AFTER.inWholeSeconds
            cookie.extensions["SameSite"] = "Lax"
        }
        cookie<AdminSession>(ADMIN_SESSION) {
            serializer = AdminSessionSerializer
            transform(SessionTransportTransformerEncrypt(key.encryption, key.signing))
            cookie.path = "/"
            cookie.httpOnly = true
            cookie.maxAgeInSeconds = ADMIN_LONGEST.inWholeSeconds
            cookie.extensions["SameSite"] = "Lax"
        }
        // Only the callback needs it. Lax still sends it there, since the realm sends the browser
        // back with a plain link.
        cookie<SignInAttempt>(SIGN_IN_ATTEMPT) {
            serializer = SignInAttemptSerializer
            transform(SessionTransportTransformerEncrypt(key.encryption, key.signing))
            cookie.path = "/auth"
            cookie.httpOnly = true
            cookie.maxAgeInSeconds = SIGN_IN_TIME.inWholeSeconds
            cookie.extensions["SameSite"] = "Lax"
        }
    }
}

/**
 * Finds the shopper's session, and starts its time again, so a shopper who keeps using the shop
 * stays the same shopper.
 *
 * @return the session, or null if there's none, or it ran out
 */
internal fun ApplicationCall.shopperSession(): ShopperSession? {
    val at = application.attributes[SessionClock]()
    val session = sessions.get<ShopperSession>()?.takeIf { it.expiresAt > at } ?: return null
    return session.copy(expiresAt = at + Cart.EXPIRES_AFTER).also { sessions.set(it) }
}

/**
 * Finds the shopper whose session this is, without starting its time again, for saying who a
 * request is from without keeping a session going that only a route that uses it should.
 *
 * @return the shopper, or null if there's no session, or it ran out
 */
internal fun ApplicationCall.sessionShopper(): ShopperId? =
    sessions.get<ShopperSession>()?.takeIf { it.expiresAt > application.attributes[SessionClock]() }?.shopperId

/**
 * Finds the shopper whose session this is, as [shopperSession] does.
 *
 * @return the shopper, or null if there's no session, or it ran out
 */
internal fun ApplicationCall.shopper(): ShopperId? = shopperSession()?.shopperId

/**
 * Starts the session of a shopper who signed in, in place of any they had.
 *
 * @param shopperId the account's shopper
 */
internal fun ApplicationCall.startSignedInSession(shopperId: ShopperId) {
    sessions.set(ShopperSession(shopperId, application.attributes[SessionClock]() + Cart.EXPIRES_AFTER, signedIn = true))
}

/**
 * Finds the admin whose session this is, and starts the session's time again, up to
 * [ADMIN_LONGEST] after they signed in.
 *
 * @return the admin's session, or null if there's no session, or it ran out
 */
internal fun ApplicationCall.adminSession(): AdminSession? {
    val at = application.attributes[SessionClock]()
    val session = sessions.get<AdminSession>()?.takeIf { it.expiresAt > at } ?: return null
    return session.copy(expiresAt = minOf(at + ADMIN_IDLE, session.signedInAt + ADMIN_LONGEST)).also { sessions.set(it) }
}

/**
 * Starts an admin's session.
 *
 * @param subject the admin's ID in the realm
 */
internal fun ApplicationCall.startAdminSession(subject: String) {
    val at = application.attributes[SessionClock]()
    sessions.set(AdminSession(subject, signedInAt = at, expiresAt = at + ADMIN_IDLE))
}

/**
 * Starts a sign-in, which the browser keeps while it's away at the realm.
 *
 * @param state what the realm sends back with the code
 * @param nonce what the ID token must carry
 * @param verifier what swapping the code needs
 * @param returnTo the page on this site to go back to once signed in
 * @return the attempt
 */
internal fun ApplicationCall.startSignInAttempt(state: String, nonce: String, verifier: String, returnTo: String): SignInAttempt =
    SignInAttempt(
        state = state,
        nonce = nonce,
        verifier = verifier,
        returnTo = returnTo,
        expiresAt = application.attributes[SessionClock]() + SIGN_IN_TIME
    ).also { sessions.set(it) }

/**
 * Takes the sign-in this browser started, which can only be used once.
 *
 * @return the attempt, or null if there's none, or it ran out
 */
internal fun ApplicationCall.takeSignInAttempt(): SignInAttempt? =
    sessions.get<SignInAttempt>()
        .also { sessions.clear<SignInAttempt>() }
        ?.takeIf { it.expiresAt > application.attributes[SessionClock]() }

/**
 * Finds the shopper's session, as [shopperSession] does, or starts one for a new, anonymous shopper.
 *
 * @return the session
 */
internal fun ApplicationCall.shopperSessionOrNew(): ShopperSession =
    shopperSession() ?: startAnonymousSession()

/**
 * Starts a session for a new, anonymous shopper, in place of any there was.
 *
 * @return the session
 */
internal fun ApplicationCall.startAnonymousSession(): ShopperSession =
    ShopperSession(ShopperId.random(), application.attributes[SessionClock]() + Cart.EXPIRES_AFTER).also { sessions.set(it) }
