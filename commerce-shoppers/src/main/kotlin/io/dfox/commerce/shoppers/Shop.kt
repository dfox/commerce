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
 * Why the shop didn't do what was asked: its [status], and the [code] of the `ApiError` it sent,
 * if it sent one. A status of 0 means no answer came at all, and [code] then names the exception,
 * such as a refused connection.
 */
data class Refusal(val status: Int, val code: String?)

/**
 * The shop's HTTP API, as one shopper or admin uses it, asking in [language]. Every request is
 * timed and recorded in [stats] under its route, such as `POST /cart/{id}/items`, so that the
 * report can say which routes are slow, whoever made them.
 */
class Shop(private val client: HttpClient, private val stats: Stats, private val language: String = "en") {

    suspend fun findProducts(query: String = "", attributes: List<String> = emptyList(), after: String? = null): Result<Page<Listing>, Refusal> =
        send("GET", "/products") {
            query.takeIf { it.isNotBlank() }?.let { parameter("q", it) }
            attributes.forEach { parameter("attribute", it) }
            after?.let { parameter("after", it) }
        }

    suspend fun findFacets(query: String = ""): Result<List<Facet>, Refusal> =
        send("GET", "/products/facets") { query.takeIf { it.isNotBlank() }?.let { parameter("q", it) } }

    suspend fun createCart(): Result<Cart, Refusal> = send("POST", "/carts")

    suspend fun findCart(cartId: Uuid): Result<Cart, Refusal> = send("GET", "/cart/{id}", "/cart/$cartId")

    suspend fun addItem(cartId: Uuid, productId: Uuid, quantity: Int): Result<Cart, Refusal> =
        send("POST", "/cart/{id}/items", "/cart/$cartId/items", AddCartItem(productId, quantity))

    suspend fun changeQuantity(cartId: Uuid, productId: Uuid, quantity: Int): Result<Cart, Refusal> =
        send("PATCH", "/cart/{id}/items/{productId}", "/cart/$cartId/items/$productId", UpdateCartItemQuantity(quantity))

    suspend fun removeItem(cartId: Uuid, productId: Uuid): Result<Cart, Refusal> =
        send("DELETE", "/cart/{id}/items/{productId}", "/cart/$cartId/items/$productId")

    suspend fun acknowledgeChanges(cartId: Uuid, productId: Uuid, productVersion: Int): Result<Cart, Refusal> =
        send(
            "POST",
            "/cart/{id}/items/{productId}/acknowledge",
            "/cart/$cartId/items/$productId/acknowledge",
            AcknowledgeCartItemChanges(productVersion)
        )

    suspend fun startCheckout(cartId: Uuid): Result<Checkout, Refusal> = send("POST", "/cart/{id}/checkout", "/cart/$cartId/checkout")

    suspend fun complete(checkoutId: Uuid, paymentMethod: String): Result<Checkout, Refusal> =
        send("POST", "/checkout/{id}/complete", "/checkout/$checkoutId/complete", CompleteCheckout(paymentMethod))

    suspend fun cancel(checkoutId: Uuid): Result<Checkout, Refusal> = send("POST", "/checkout/{id}/cancel", "/checkout/$checkoutId/cancel")

    suspend fun findAdminProducts(after: String? = null): Result<Page<AdminProduct>, Refusal> =
        send("GET", "/admin/products") { after?.let { parameter("after", it) } }

    suspend fun findAdminProduct(productId: Uuid): Result<AdminProduct, Refusal> =
        send("GET", "/admin/products/{id}", "/admin/products/$productId")

    suspend fun updateProduct(productId: Uuid, update: UpdateProduct): Result<AdminProduct, Refusal> =
        send("PUT", "/admin/products/{id}", "/admin/products/$productId", update)

    suspend fun receiveStock(productId: Uuid, quantity: Int): Result<AdminProduct, Refusal> =
        send("POST", "/admin/products/{id}/stock/receive", "/admin/products/$productId/stock/receive", ChangeStock(quantity))

    suspend fun findSubscriptions(): Result<Messaging, Refusal> = send("GET", "/admin/subscriptions")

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
        val started = TimeSource.Monotonic.markNow()
        val name = "$method $route"
        return try {
            val response = client.request(path) {
                this.method = HttpMethod.parse(method)
                header(HttpHeaders.AcceptLanguage, language)
                body?.let {
                    contentType(ContentType.Application.Json)
                    setBody(commerceObjectMapper.writeValueAsString(it))
                }
                configure()
            }
            val text = response.bodyAsText()
            stats.record(name, started.elapsedNow(), response.status.value)
            if (response.status.isSuccess()) {
                Ok(commerceObjectMapper.readValue(text, jacksonTypeRef<T>()))
            }
            else {
                Err(Refusal(response.status.value, codeOf(text)))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            stats.record(name, started.elapsedNow(), NO_ANSWER)
            Err(Refusal(NO_ANSWER, e::class.simpleName))
        }
    }

    /** The code of the `ApiError` in [body], or null if it isn't one, such as the empty body of a 404 */
    private fun codeOf(body: String): String? =
        try {
            commerceObjectMapper.readTree(body)?.get("code")?.asText()
        } catch (_: Exception) {
            null
        }

    companion object {
        /** The status recorded for a request that had no answer at all */
        const val NO_ANSWER = 0
    }
}
