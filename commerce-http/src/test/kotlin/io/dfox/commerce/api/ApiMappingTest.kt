package io.dfox.commerce.api

import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import kotlin.time.Duration.Companion.minutes
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemProductVersionChanged
import io.dfox.commerce.domain.sales.cart.CartItemQuantityUpdated
import io.dfox.commerce.service.sales.checkout.CheckoutView
import io.dfox.commerce.domain.sales.cart.CartItemRemoved
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.catalog.search.ListingCursor
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.catalog.published.ProductText as DomainProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.product.ProductChange as DomainProductChange
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.MissingKey
import io.dfox.commerce.validation.NoLanguage
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant
import io.dfox.commerce.domain.Money as DomainMoney

class ApiMappingTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val cartId = CartId.random()
    private val productId = ProductId.random()

    @Test
    fun `cart item changes keep their fields`() {
        assertEquals(
            Event.CartItemQuantityUpdated(
                cartId = cartId.value,
                sequenceNumber = 2,
                createdAt = at,
                productId = productId.value,
                quantity = 3
            ),
            CartItemQuantityUpdated(
                id = cartId,
                sequenceNumber = 2,
                createdAt = at,
                productId,
                quantity = 3
            ).toApi()
        )
        assertEquals(
            Event.CartItemRemoved(
                cartId = cartId.value,
                sequenceNumber = 3,
                createdAt = at,
                productId = productId.value
            ),
            CartItemRemoved(
                id = cartId,
                sequenceNumber = 3,
                createdAt = at,
                productId
            ).toApi()
        )
        assertEquals(
            Event.CartItemProductVersionChanged(
                cartId = cartId.value,
                sequenceNumber = 4,
                createdAt = at,
                productId = productId.value,
                productVersion = 2
            ),
            CartItemProductVersionChanged(
                id = cartId,
                sequenceNumber = 4,
                createdAt = at,
                productId,
                productVersion = 2
            ).toApi()
        )
    }

    @Test
    fun `a voided payment names its authorization`() {
        assertEquals(
            Event.PaymentVoided(
                sequenceNumber = 4,
                createdAt = at,
                reference = "checkout-1",
                authorizationId = "auth_1"
            ),
            PaymentVoided(
                sequenceNumber = 4,
                createdAt = at,
                reference = "checkout-1",
                idempotencyKey = "void-1",
                authorizationId = "auth_1"
            ).toApi()
        )
    }

    @Test
    fun `a failed payment has a code and only a decline has a reason`() {
        fun failed(error: PaymentError) = PaymentFailed(
            sequenceNumber = 1,
            createdAt = at,
            reference = null,
            idempotencyKey = "capture-1",
            authorizationId = "auth_1",
            error = error
        ).toApi() as Event.PaymentFailed

        assertEquals("DECLINED" to "EXPIRED_CARD", failed(PaymentDeclined(DeclineReason.EXPIRED_CARD)).let { it.error to it.reason })
        assertEquals(
            listOf("INVALID_PAYMENT_METHOD" to null, "UNAVAILABLE" to null, "AUTHORIZATION_NOT_FOUND" to null, "AUTHORIZATION_CLOSED" to null),
            listOf(InvalidPaymentMethod("pm"), PaymentUnavailable, AuthorizationNotFound("a"), AuthorizationClosed("a"))
                .map { failed(it).let { event -> event.error to event.reason } }
        )
    }

    @Test
    fun `a checkout shows whether it is completing and keeps a line for a missing product`() {
        val price = DomainMoney.usd(250).unwrap()
        val started = Checkout.applyStarted(
            Checkout.create(
                CheckoutId.random(),
                cartId,
                cartVersion = 1,
                reservationId = ReservationId.random(),
                lines = listOf(CheckoutLine(productId, 2, price)),
                expiresAt = at,
                at
            )
        )
        val completing = started.applyEvent(started.beginCompletion(at - 1.minutes).unwrap())

        val checkout = CheckoutView(completing, emptyMap()).toApi(emptyList())

        assertEquals("COMPLETING", checkout.status)
        assertEquals(
            CheckoutItem(
                productId = productId.value,
                sku = "",
                name = "",
                quantity = 2,
                unitPrice = Money("2.50", "USD"),
                lineTotal = Money("5.00", "USD")
            ),
            checkout.items.single()
        )
    }

    @Test
    fun `field problems write keys and locales as text`() {
        assertEquals(
            listOf(
                FieldProblem.MissingKey("translations", "en"),
                FieldProblem.NoLanguage("translations.und", "und"),
                FieldProblem.InvalidUuid("id", "not-a-uuid")
            ),
            listOf(
                FieldInvalid("translations", MissingKey("en")),
                FieldInvalid("translations", FieldInvalid("und", NoLanguage(Locale.ROOT))),
                FieldInvalid("id", InvalidUuid("not-a-uuid"))
            ).toApi()
        )
    }

    @Test
    fun `a text change is only a change in the reader's language`() {
        fun translations(spanishName: String) = ProductTranslations.of(
            mapOf(
                Locale.ENGLISH to DomainProductText.of("Lamp", "A lamp").unwrap(),
                Locale.forLanguageTag("es") to DomainProductText.of(spanishName, "Una lámpara").unwrap()
            )
        ).unwrap()
        val change = DomainProductChange.TranslationsChanged(translations("Lámpara"), translations("Lámpara de mesa"))

        assertEquals(emptyList(), change.toApi(Locale.LanguageRange.parse("en")))
        assertEquals(
            listOf(ProductChange.NameChanged("Lámpara", "Lámpara de mesa")),
            change.toApi(Locale.LanguageRange.parse("es-MX"))
        )
    }

    @Test
    fun `a cursor is read back as the place it was made from`() {
        val order = OrderCursor(Instant.parse("2026-01-01T12:00:00.123456789Z"), OrderId.random())
        // A key holds spaces, and characters that sort before them
        val product = ProductCursor(rank = 2, key = "desk lamp\u0001LAMP-01", productId = ProductId.random())
        val listing = ListingCursor(rank = 1, key = "dog lead\u0001x", listingId = ProductId.random().value)

        assertEquals(order, orderCursor(order.toApi()))
        assertEquals(product, productCursor(product.toApi()))
        assertEquals(listing, listingCursor(listing.toApi()))
    }

    @Test
    fun `a cursor that wasn't made by the server isn't read`() {
        listOf("not base64!", "", "bm8gc3BhY2U").forEach { cursor ->
            assertNull(orderCursor(cursor), cursor)
            // The last decodes as "no space", whose first word isn't a rank
            assertNull(productCursor(cursor), cursor)
            assertNull(listingCursor(cursor), cursor)
        }
    }
}
