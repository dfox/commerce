package io.dfox.commerce.api

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.cart.CartItemProductVersionChanged
import io.dfox.commerce.domain.cart.CartItemQuantityUpdated
import io.dfox.commerce.service.checkout.CheckoutView
import io.dfox.commerce.domain.cart.CartItemRemoved
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationId
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.payment.AuthorizationClosed
import io.dfox.commerce.domain.payment.AuthorizationNotFound
import io.dfox.commerce.domain.payment.DeclineReason
import io.dfox.commerce.domain.payment.InvalidPaymentMethod
import io.dfox.commerce.domain.payment.PaymentDeclined
import io.dfox.commerce.domain.payment.PaymentError
import io.dfox.commerce.domain.payment.PaymentFailed
import io.dfox.commerce.domain.payment.PaymentUnavailable
import io.dfox.commerce.domain.payment.PaymentVoided
import io.dfox.commerce.domain.product.ProductId
import io.dfox.commerce.domain.product.ProductText as DomainProductText
import io.dfox.commerce.domain.product.ProductTranslations
import io.dfox.commerce.domain.product.ProductChange as DomainProductChange
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.MissingKey
import io.dfox.commerce.validation.NoLanguage
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant
import io.dfox.commerce.domain.Money as DomainMoney

class ApiMappingTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val cartId = CartId.random()
    private val productId = ProductId.random()

    @Test
    fun testCartItemChangesKeepTheirFields() {
        assertEquals(
            Event.CartItemQuantityUpdated(cartId.value, 2, at, productId.value, 3),
            CartItemQuantityUpdated(cartId, 2, at, productId, 3).toApi()
        )
        assertEquals(
            Event.CartItemRemoved(cartId.value, 3, at, productId.value),
            CartItemRemoved(cartId, 3, at, productId).toApi()
        )
        assertEquals(
            Event.CartItemProductVersionChanged(cartId.value, 4, at, productId.value, 2),
            CartItemProductVersionChanged(cartId, 4, at, productId, 2).toApi()
        )
    }

    @Test
    fun testAVoidedPaymentNamesItsAuthorization() {
        assertEquals(
            Event.PaymentVoided(4, at, "checkout-1", "auth_1"),
            PaymentVoided(4, at, "checkout-1", "auth_1").toApi()
        )
    }

    @Test
    fun testAFailedPaymentHasACodeAndOnlyADeclineHasAReason() {
        fun failed(error: PaymentError) = PaymentFailed(1, at, null, "auth_1", error).toApi() as Event.PaymentFailed

        assertEquals("DECLINED" to "EXPIRED_CARD", failed(PaymentDeclined(DeclineReason.EXPIRED_CARD)).let { it.error to it.reason })
        assertEquals(
            listOf("INVALID_PAYMENT_METHOD" to null, "UNAVAILABLE" to null, "AUTHORIZATION_NOT_FOUND" to null, "AUTHORIZATION_CLOSED" to null),
            listOf(InvalidPaymentMethod("pm"), PaymentUnavailable, AuthorizationNotFound("a"), AuthorizationClosed("a"))
                .map { failed(it).let { event -> event.error to event.reason } }
        )
    }

    @Test
    fun testACheckoutShowsWhetherItIsCompletingAndKeepsALineForAMissingProduct() {
        val price = DomainMoney.usd(250).unwrap()
        val reservation = Reservation(
            ReservationId.random(),
            cartId,
            1,
            listOf(ReservationLine(productId, 2, price)),
            at,
            ReservationStatus.Completing
        )

        val checkout = CheckoutView(reservation, emptyMap()).toApi(emptyList())

        assertEquals("COMPLETING", checkout.status)
        assertEquals(
            CheckoutItem(productId.value, "", "", 2, Money("2.50", "USD"), Money("5.00", "USD")),
            checkout.items.single()
        )
    }

    @Test
    fun testFieldProblemsWriteKeysAndLocalesAsText() {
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
    fun testATextChangeIsOnlyAChangeInTheReadersLanguage() {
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
}
