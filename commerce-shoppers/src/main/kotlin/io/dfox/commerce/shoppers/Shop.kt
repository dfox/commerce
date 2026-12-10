package io.dfox.commerce.shoppers

import com.fasterxml.jackson.module.kotlin.jacksonTypeRef
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.api.AcknowledgeCartItemChanges
import io.dfox.commerce.api.AddCartItem
import io.dfox.commerce.api.AdminProduct
import io.dfox.commerce.api.Cart
import io.dfox.commerce.api.ChangeStock
import io.dfox.commerce.api.Checkout
import io.dfox.commerce.api.CompleteCheckout
import io.dfox.commerce.api.Facet
import io.dfox.commerce.api.Listing
import io.dfox.commerce.api.Messaging
import io.dfox.commerce.api.Page
import io.dfox.commerce.api.SalesSummary
import io.dfox.commerce.api.UpdateCartItemQuantity
import io.dfox.commerce.api.UpdateProduct
import io.dfox.commerce.http.commerceObjectMapper
import io.ktor.client.HttpClient
import io.ktor.client.request.bearerAuth
import io.ktor.client.request.header
import io.ktor.client.request.parameter
import io.ktor.client.request.request
import io.ktor.client.request.setBody
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.contentType
import io.ktor.http.isSuccess
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource
import kotlin.uuid.Uuid

/**
 * Why the shop didn't do what was asked.
 *
 * @property status the HTTP status, or 0 if no answer came at all
 * @property code the code of the `ApiError` the shop sent, or null if it sent none, or the name of
 * the exception when no answer came, such as a refused connection
 */
data class Refusal(val status: Int, val code: String?)

/**
 * The shop's HTTP API, as one shopper or admin uses it, asking in [language]. Every request is
 * timed and recorded in [stats] under its route, such as `POST /cart/items`, so that the
 * report can say which routes are slow, whoever made them. It keeps the session the shop gives,
 * as a browser keeps its cookie, so each shopper finds their own cart.
 *
 * @param client what sends the requests
 * @param stats where each request is recorded
 * @param language the language every request asks in
 * @param token gives the admin's bearer token, which every request sends, or null for a shopper, who
 * has none
 */
class Shop(
    private val client: HttpClient,
    private val stats: Stats,
    private val language: String = "en",
    private val token: (suspend () -> String?)? = null
) {

    /** The session cookie the shop last set, as a Cookie header sends it, or null before it sets one */
    @Volatile
    private var session: String? = null

    /**
     * Reads a page of the shop's list.
     *
     * @param query what to search for, or blank for every product
     * @param attributes the values to narrow the list to, each as `attributeId:value`
     * @param after where the page starts, from the page before's `next`, or null for the first page
     * @return the page, or why the shop refused it
     */
    suspend fun findProducts(query: String = "", attributes: List<String> = emptyList(), after: String? = null): Result<Page<Listing>, Refusal> =
        send("GET", "/products") {
            query.takeIf { it.isNotBlank() }?.let { parameter("q", it) }
            attributes.forEach { parameter("attribute", it) }
            after?.let { parameter("after", it) }
        }

    /**
     * Reads what the list can be narrowed by.
     *
     * @param query what the list is searched for, or blank for every product
     * @return the facets, or why the shop refused them
     */
    suspend fun findFacets(query: String = ""): Result<List<Facet>, Refusal> =
        send("GET", "/products/facets") { query.takeIf { it.isNotBlank() }?.let { parameter("q", it) } }

    /**
     * Makes an empty cart.
     *
     * @return the cart, or why the shop refused it
     */
    suspend fun createCart(): Result<Cart, Refusal> = send("POST", "/cart")

    /**
     * Reads the shopper's cart.
     *
     * @return the cart, or why the shop refused it
     */
    suspend fun findCart(): Result<Cart, Refusal> = send("GET", "/cart")

    /**
     * Puts a product in the shopper's cart.
     *
     * @param productId the product
     * @param quantity how many
     * @return the cart after the change, or why the shop refused it
     */
    suspend fun addItem(productId: Uuid, quantity: Int): Result<Cart, Refusal> =
        send("POST", "/cart/items", body = AddCartItem(productId, quantity))

    /**
     * Sets how many of a product the shopper's cart holds.
     *
     * @param productId the product
     * @param quantity how many
     * @return the cart after the change, or why the shop refused it
     */
    suspend fun changeQuantity(productId: Uuid, quantity: Int): Result<Cart, Refusal> =
        send("PATCH", "/cart/items/{productId}", "/cart/items/$productId", UpdateCartItemQuantity(quantity))

    /**
     * Takes a product out of the shopper's cart.
     *
     * @param productId the product
     * @return the cart after the change, or why the shop refused it
     */
    suspend fun removeItem(productId: Uuid): Result<Cart, Refusal> =
        send("DELETE", "/cart/items/{productId}", "/cart/items/$productId")

    /**
     * Records that the shopper saw what changed in an item's product.
     *
     * @param productId the product
     * @param productVersion the version of the product the shopper was shown
     * @return the cart after the change, or why the shop refused it
     */
    suspend fun acknowledgeChanges(productId: Uuid, productVersion: Int): Result<Cart, Refusal> =
        send(
            "POST",
            "/cart/items/{productId}/acknowledge",
            "/cart/items/$productId/acknowledge",
            AcknowledgeCartItemChanges(productVersion)
        )

    /**
     * Starts a checkout of the shopper's cart.
     *
     * @return the checkout, or why the shop refused it
     */
    suspend fun startCheckout(): Result<Checkout, Refusal> = send("POST", "/cart/checkout")

    /**
     * Pays for a checkout.
     *
     * @param checkoutId the checkout
     * @param paymentMethod the card's token
     * @return the checkout after paying, or why the shop refused it
     */
    suspend fun complete(checkoutId: Uuid, paymentMethod: String): Result<Checkout, Refusal> =
        send("POST", "/checkout/{id}/complete", "/checkout/$checkoutId/complete", CompleteCheckout(paymentMethod))

    /**
     * Cancels a checkout.
     *
     * @param checkoutId the checkout
     * @return the checkout after cancelling, or why the shop refused it
     */
    suspend fun cancel(checkoutId: Uuid): Result<Checkout, Refusal> = send("POST", "/checkout/{id}/cancel", "/checkout/$checkoutId/cancel")

    /**
     * Reads a page of the admin's product list.
     *
     * @param after where the page starts, from the page before's `next`, or null for the first page
     * @return the page, or why the shop refused it
     */
    suspend fun findAdminProducts(after: String? = null): Result<Page<AdminProduct>, Refusal> =
        send("GET", "/admin/products") { after?.let { parameter("after", it) } }

    /**
     * Reads a product as the admin sees it.
     *
     * @param productId the product
     * @return the product, or why the shop refused it
     */
    suspend fun findAdminProduct(productId: Uuid): Result<AdminProduct, Refusal> =
        send("GET", "/admin/products/{id}", "/admin/products/$productId")

    /**
     * Changes a product.
     *
     * @param productId the product
     * @param update the change, with the version that was read
     * @return the product after the change, or why the shop refused it
     */
    suspend fun updateProduct(productId: Uuid, update: UpdateProduct): Result<AdminProduct, Refusal> =
        send("PUT", "/admin/products/{id}", "/admin/products/$productId", update)

    /**
     * Receives stock of a product.
     *
     * @param productId the product
     * @param quantity how many
     * @return the product after the change, or why the shop refused it
     */
    suspend fun receiveStock(productId: Uuid, quantity: Int): Result<AdminProduct, Refusal> =
        send("POST", "/admin/products/{id}/stock/receive", "/admin/products/$productId/stock/receive", ChangeStock(quantity))

    /**
     * Reads how far events have got between contexts.
     *
     * @return the subscriptions, or why the shop refused them
     */
    suspend fun findSubscriptions(): Result<Messaging, Refusal> = send("GET", "/admin/subscriptions")

    /**
     * Reads what the sales have come to.
     *
     * @return the summary, or why the shop refused it
     */
    suspend fun findSalesSummary(): Result<SalesSummary, Refusal> = send("GET", "/admin/sales/summary")

    /**
     * Sends a request to [path], recorded under [route], with [body] as JSON, and reads the answer
     * as a [T]. Anything but a success is a [Refusal], including no answer at all, so a shopper
     * can decide what to do about it, and the report can count it.
     */
    private suspend inline fun <reified T> send(
        method: String,
        route: String,
        path: String = route,
        body: Any? = null,
        crossinline configure: io.ktor.client.request.HttpRequestBuilder.() -> Unit = {}
    ): Result<T, Refusal> {
        var started = TimeSource.Monotonic.markNow()
        val name = "$method $route"
        return try {
            val bearer = token?.invoke()
            // Fetching the admin's token is Keycloak's time, not the shop's
            started = TimeSource.Monotonic.markNow()
            val response = client.request(path) {
                this.method = HttpMethod.parse(method)
                header(HttpHeaders.AcceptLanguage, language)
                bearer?.let { bearerAuth(it) }
                session?.let { header(HttpHeaders.Cookie, it) }
                body?.let {
                    contentType(ContentType.Application.Json)
                    setBody(commerceObjectMapper.writeValueAsString(it))
                }
                configure()
            }
            val text = response.bodyAsText()
            // Only its name and value go back, as a browser sends them
            response.headers.getAll(HttpHeaders.SetCookie)
                ?.firstOrNull { it.startsWith("$SESSION_COOKIE=") }
                ?.let { cookie -> session = cookie.substringBefore(';') }
            val elapsed = started.elapsedNow()
            // Read before it's recorded, so an answer that can't be read is still recorded once, as what it was
            val result = if (response.status.isSuccess()) {
                readOrRefuse<T>(response.status.value, text)
            }
            else {
                Err(Refusal(response.status.value, codeOf(text)))
            }
            stats.record(name, elapsed, response.status.value)
            result
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            stats.record(name, started.elapsedNow(), NO_ANSWER)
            Err(Refusal(NO_ANSWER, e::class.simpleName))
        }
    }

    /** The successful answer in [text] as a [T], or a [Refusal] saying it can't be read, such as a balancer's page */
    private inline fun <reified T> readOrRefuse(status: Int, text: String): Result<T, Refusal> =
        try {
            Ok(commerceObjectMapper.readValue(text, jacksonTypeRef<T>()))
        } catch (e: Exception) {
            Err(Refusal(status, "Unreadable: ${e::class.simpleName}"))
        }

    /** The code of the `ApiError` in [body], or null if it isn't one, such as the empty body of a 404 */
    private fun codeOf(body: String): String? =
        try {
            commerceObjectMapper.readTree(body)?.get("code")?.asText()
        } catch (_: Exception) {
            null
        }

    /** The status of a request with no answer */
    companion object {
        /** The status recorded for a request that had no answer at all */
        const val NO_ANSWER = 0

        /** The name of the cookie that holds a shopper's session */
        private const val SESSION_COOKIE = "commerce-shopper"
    }
}
