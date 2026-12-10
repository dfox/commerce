package io.dfox.commerce.http

import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.api.Session
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.service.Actor
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.ktor.server.application.ApplicationCall
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.encodeURLParameter
import io.ktor.server.application.Application
import io.ktor.server.application.install
import io.ktor.server.auth.Authentication
import io.ktor.server.auth.AuthenticationStrategy
import io.ktor.server.auth.authenticate
import io.ktor.server.auth.bearer
import io.ktor.server.auth.session
import io.ktor.server.request.uri
import io.ktor.server.response.respond
import io.ktor.server.response.respondRedirect
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.get
import io.ktor.server.routing.post
import io.ktor.server.sessions.clear
import io.ktor.server.sessions.sessions
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import kotlinx.coroutines.withContext

/**
 * Someone allowed to use the admin page.
 *
 * @property subject their ID in the realm, which for the simulated admin is its service account's
 */
internal data class Admin(val subject: String)

/** Lets a request in with an admin's session cookie */
private const val ADMIN_BY_SESSION = "admin-session"

/** Lets a request in with an admin's session cookie, and sends a browser without one to sign in */
private const val ADMIN_PAGE = "admin-page"

/** Lets a request in with a bearer token for someone with the admin role */
private const val ADMIN_BY_TOKEN = "admin-token"

/**
 * Lets requests in as an admin, with a session cookie from signing in or a bearer token from the
 * realm, as [adminOnly] and [adminPages] ask.
 *
 * @param keycloak the realm that makes the tokens
 */
internal fun Application.configureAdmins(keycloak: Keycloak) {
    install(Authentication) {
        session<AdminSession>(ADMIN_BY_SESSION) {
            validate { adminSession()?.let { session -> Admin(session.subject) } }
            // Left for the token's, which answers 401, so a page's script sees why it was refused
            challenge { }
        }
        session<AdminSession>(ADMIN_PAGE) {
            validate { adminSession()?.let { session -> Admin(session.subject) } }
            challenge { call.respondRedirect(signInPath(call.request.uri)) }
        }
        bearer(ADMIN_BY_TOKEN) {
            authenticate { credential -> keycloak.bearer(credential.token)?.takeIf { it.isAdmin }?.let { Admin(it.subject) } }
        }
    }
}

/**
 * Serves [build]'s routes only to an admin, with a session or a bearer token. Anyone else is
 * answered 401.
 *
 * @param build the routes
 */
internal fun Route.adminOnly(build: Route.() -> Unit) {
    val _ = authenticate(ADMIN_BY_SESSION, ADMIN_BY_TOKEN, strategy = AuthenticationStrategy.FirstSuccessful, build = build)
}

/**
 * Serves [build]'s pages only to an admin with a session, and sends anyone else to sign in. The
 * pages hold no data, only what fetches it, so this is so the admin is asked to sign in before the
 * page starts rather than to keep it secret.
 *
 * @param build the routes
 */
internal fun Route.adminPages(build: Route.() -> Unit) {
    val _ = authenticate(ADMIN_PAGE, build = build)
}

/** Where to send a browser to sign in, which comes back to [returnTo] afterwards */
private fun signInPath(returnTo: String): String =
    "/auth/sign-in?to=${returnTo.encodeURLParameter()}"

/**
 * Serves signing in and out. Signing in sends the browser to the realm with a sealed note of what
 * it was sent with, which `/auth/callback` checks the answer against before it swaps the code for
 * the person's ID token. A sign-in that goes back to an admin page gives an admin a session, and
 * any other signs a shopper in, moving the cart they had as an anonymous shopper to their account.
 *
 * @param keycloak the realm people sign in to
 * @param shopUrl the shop's address as a browser reaches it, which the realm sends browsers back to
 * @param cartService for moving a shopper's cart to their account
 */
internal fun Route.signInRoutes(keycloak: Keycloak, shopUrl: String, cartService: CartService) {
    val callbackUrl = "$shopUrl/auth/callback"

    get("/auth/sign-in") {
        val attempt = call.startSignInAttempt(
            state = randomToken(),
            nonce = randomToken(),
            verifier = randomToken(),
            returnTo = call.request.queryParameters["to"]?.takeIf(::isOnThisSite) ?: "/"
        )
        call.respondRedirect(keycloak.signInUrl(callbackUrl, attempt.state, attempt.nonce, challengeOf(attempt.verifier)))
    }

    get("/auth/callback") {
        val attempt = call.takeSignInAttempt()
        val code = call.request.queryParameters["code"]
        // A state that isn't this browser's is someone else's sign-in, which would sign the browser
        // in as them
        if (attempt == null || code == null || call.request.queryParameters["state"] != attempt.state) {
            call.respondText(SIGN_IN_LOST, status = HttpStatusCode.BadRequest)
            return@get
        }
        keycloak.signIn(code, callbackUrl, attempt.verifier, attempt.nonce).mapBoth(
            success = { signedIn ->
                when {
                    !isAdminPage(attempt.returnTo) -> call.signInShopper(signedIn, attempt.returnTo, cartService)
                    signedIn.isAdmin -> {
                        call.startAdminSession(signedIn.subject)
                        call.respondRedirect(attempt.returnTo)
                    }
                    else -> call.respondText(NOT_AN_ADMIN, ContentType.Text.Html, HttpStatusCode.Forbidden)
                }
            },
            failure = { failed ->
                when (failed) {
                    is SignInFailed.CodeRefused, SignInFailed.InvalidToken ->
                        call.respondText(SIGN_IN_LOST, status = HttpStatusCode.BadRequest)
                    SignInFailed.Unreachable ->
                        call.respondText("Keycloak can't be reached. Try again later.", status = HttpStatusCode.BadGateway)
                }
            }
        )
    }

    // Whether the shopper signed in, so the shop can offer to sign them in or out
    get("/auth/session") {
        call.respond(Session(signedIn = call.shopperSession()?.signedIn == true))
    }

    // A form's POST, so another site can't sign someone out with a link or an image, and only from
    // this site, since SameSite keeps the cookies from another site's form but a browser still takes
    // the answer that clears them. A signed-in shopper becomes a visitor with no cart, and their
    // cart stays with their account, while an anonymous shopper's session is kept, since only an
    // admin signed out.
    post("/auth/sign-out") {
        if (!call.isFromThisSite(shopUrl)) {
            call.respondText(SIGN_OUT_ELSEWHERE, status = HttpStatusCode.Forbidden)
            return@post
        }
        call.sessions.clear<AdminSession>()
        if (call.shopperSession()?.signedIn == true) {
            call.sessions.clear<ShopperSession>()
        }
        call.respondRedirect(keycloak.signOutUrl("$shopUrl/"))
    }
}

/** Whether [path] is one of the admin's pages, whose sign-in makes an admin's session */
private fun isAdminPage(path: String): Boolean =
    path == "/admin" || path.startsWith("/admin/") || path.startsWith("/admin?")

/**
 * Signs a shopper in to their account, moving the cart they had as an anonymous shopper to it, and
 * sends them back to [returnTo]. A shopper who was signed in already keeps their own cart where it is.
 */
private suspend fun ApplicationCall.signInShopper(signedIn: SignedIn, returnTo: String, cartService: CartService) {
    val account = ShopperId.of(signedIn.subject)
        .getOrThrow { IllegalStateException("The realm's subject isn't a UUID: ${signedIn.subject}") }
    val anonymous = shopperSession()?.takeUnless { it.signedIn }?.shopperId
    if (anonymous == null || anonymous == account) {
        startSignedInSession(account)
        respondRedirect(returnTo)
        return
    }
    // The person signing in moves the cart, so it's done as their account rather than the anonymous shopper
    withContext(Actor.Shopper(account)) { cartService.moveCart(anonymous, account) }.mapBoth(
        success = {
            startSignedInSession(account)
            respondRedirect(returnTo)
        },
        failure = { error ->
            when (error) {
                // Another request changed the cart, or the account's, while the shopper signed in
                is CartServiceError.CartRefused, is CartServiceError.ShopperRefused ->
                    respondText(CART_CHANGED, status = HttpStatusCode.Conflict)
                is CartServiceError.NoCart, is CartServiceError.ProductNotFound, is CartServiceError.ProductVersionNotFound,
                is CartServiceError.InsufficientStock, is CartServiceError.ProductsNotFound, is CartServiceError.CartExpiryFailed,
                is CartServiceError.ShopperLeaveFailed ->
                    throw IllegalStateException("Moving a cart can't fail this way: $error")
            }
        }
    )
}

/**
 * Whether [path] is a page on this site, so signing in can't be made to send a browser elsewhere.
 * Browsers drop tabs and line breaks from a URL before reading it, so `/`, a tab and `/` is read
 * as `//`, another site. A path with any space or control character is refused, which no page here
 * has.
 */
private fun isOnThisSite(path: String): Boolean =
    path.startsWith("/") &&
        !path.startsWith("//") &&
        !path.startsWith("/\\") &&
        path.none { char -> char.isWhitespace() || char.isISOControl() }

/**
 * Whether the request came from one of this site's pages, by what the browser says sent it. A
 * browser says so in `Sec-Fetch-Site`, and an older one in `Origin`. A request with neither didn't
 * come from a browser, so it can't carry a browser's cookies without the sender holding them.
 */
private fun ApplicationCall.isFromThisSite(shopUrl: String): Boolean {
    val site = request.headers["Sec-Fetch-Site"]
    val origin = request.headers[HttpHeaders.Origin]
    return when {
        site != null -> site == "same-origin"
        origin != null -> origin == shopUrl.trimEnd('/')
        else -> true
    }
}

/** 32 random bytes, as text that's safe in a URL */
private fun randomToken(): String =
    ByteArray(TOKEN_BYTES).also { random.nextBytes(it) }.let { base64Url.encodeToString(it) }

/** The hash of [verifier] that the realm is sent, which only the verifier itself matches */
private fun challengeOf(verifier: String): String =
    base64Url.encodeToString(MessageDigest.getInstance("SHA-256").digest(verifier.toByteArray()))

private const val TOKEN_BYTES = 32

private val random = SecureRandom()

private val base64Url = Base64.getUrlEncoder().withoutPadding()

private const val CART_CHANGED = "Your cart changed while you were signing in. Go back to the shop and sign in again."

private const val SIGN_OUT_ELSEWHERE = "Signing out has to be done from the shop's own pages."

private const val SIGN_IN_LOST = "This sign-in has expired, or wasn't started in this browser. Go back to the page and sign in again."

/** The page for someone who signed in but isn't an admin, who can only sign out to try another account */
private val NOT_AN_ADMIN = """
    <!doctype html>
    <html lang="en">
      <head><meta charset="UTF-8"><title>Not an admin</title><link rel="stylesheet" href="/app.css"></head>
      <body>
        <main>
          <h1>Not an admin</h1>
          <p>That account can't use the admin page. Sign out to sign in with another.</p>
          <form method="post" action="/auth/sign-out"><button type="submit">Sign out</button></form>
        </main>
      </body>
    </html>
""".trimIndent()
