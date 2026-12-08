package io.dfox.commerce.api

import io.dfox.commerce.domain.sales.shopper.ShopperId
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
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.backoffice.ProductHistoryCursor
import io.dfox.commerce.service.backoffice.EntityHistoryCursor
import io.dfox.commerce.service.backoffice.RecordCursor
import io.dfox.commerce.validation.DuplicateKey as DomainDuplicateKey
import io.dfox.commerce.validation.MalformedLanguageTag as DomainMalformedLanguageTag
import io.dfox.commerce.validation.MaxDecimalPlacesExceeded as DomainMaxDecimalPlacesExceeded
import io.dfox.commerce.validation.MaxLengthExceeded as DomainMaxLengthExceeded
import io.dfox.commerce.validation.MaxWholeDigitsExceeded as DomainMaxWholeDigitsExceeded
import io.dfox.commerce.validation.Negative as DomainNegative
import io.dfox.commerce.validation.PatternMismatch as DomainPatternMismatch
import io.dfox.commerce.validation.Required as DomainRequired
import io.dfox.commerce.validation.ValidationErrors
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeCursor
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.order.OrderReturn as DomainOrderReturn
import io.dfox.commerce.domain.sales.order.ReturnLine as DomainReturnLine
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.inventory.ReservationHeld
import io.dfox.commerce.service.backoffice.EntityEvent
import java.math.BigDecimal
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import kotlin.test.assertFailsWith
import io.dfox.commerce.service.backoffice.EntityVersionView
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

        val deadLetter = DeadLetterCursor(Instant.parse("2026-01-01T12:00:00Z"), DeadLetterId.random())
        val sales = ProductSalesCursor(unitsSold = 3, ProductId.random())

        assertEquals(order, orderCursor(order.toApi()))
        assertEquals(product, productCursor(product.toApi()))
        assertEquals(listing, listingCursor(listing.toApi()))
        assertEquals(deadLetter, deadLetterCursor(deadLetter.toApi()))
        assertEquals(sales, productSalesCursor(sales.toApi()))
        assertEquals(ProductHistoryCursor(4), productHistoryCursor(ProductHistoryCursor(4).toApi()))
        assertEquals(EntityHistoryCursor(7), entityHistoryCursor(EntityHistoryCursor(7).toApi()))
        // A record's ID is the log's own, which isn't a UUID
        val record = RecordCursor(Instant.parse("2026-01-01T12:00:00.5Z"), "carts-0-17")
        assertEquals(record, recordCursor(record.toApi()))
    }

    @Test
    fun `a cursor that wasn't made by the server isn't read`() {
        listOf("not base64!", "", "bm8gc3BhY2U").forEach { cursor ->
            assertNull(orderCursor(cursor), cursor)
            // The last decodes as "no space", whose first word isn't a rank
            assertNull(productCursor(cursor), cursor)
            assertNull(listingCursor(cursor), cursor)
            assertNull(deadLetterCursor(cursor), cursor)
            assertNull(productSalesCursor(cursor), cursor)
            assertNull(productHistoryCursor(cursor), cursor)
            assertNull(entityHistoryCursor(cursor), cursor)
            assertNull(recordCursor(cursor), cursor)
        }
    }

    @Test
    fun `a cursor whose parts aren't what the server writes isn't read`() {
        val id = ProductId.random()

        assertNull(productCursor(encode("first desk-lamp $id")))
        assertNull(productCursor(encode("1 desk-lamp not-an-id")))
        assertNull(listingCursor(encode("1 desk-lamp not-an-id")))
        assertNull(orderCursor(encode("yesterday ${OrderId.random()}")))
        assertNull(deadLetterCursor(encode("2026-01-01T12:00:00Z not-an-id")))
        assertNull(productSalesCursor(encode("three $id")))
        assertNull(productSalesCursor(encode("3 not-an-id")))
        assertNull(recordCursor(encode("yesterday carts-0-17")))
    }

    @Test
    fun `each kind of field problem is written under its path`() {
        assertEquals(
            listOf(
                FieldProblem.MaxLengthExceeded("name", expected = 100, actual = 101),
                FieldProblem.PatternMismatch("sku"),
                FieldProblem.Negative("price", "-1.00"),
                FieldProblem.MaxDecimalPlacesExceeded("price", expected = 2, actual = 3),
                FieldProblem.MaxWholeDigitsExceeded("price", expected = 10, actual = 11),
                FieldProblem.DuplicateKey("translations", "es-MX"),
                FieldProblem.MalformedLanguageTag("translations", "e_s"),
                FieldProblem.Required("translations.en.name"),
                FieldProblem.Required("translations.en.description")
            ),
            listOf(
                FieldInvalid("name", DomainMaxLengthExceeded(100, 101)),
                FieldInvalid("sku", DomainPatternMismatch("\\S+", "has space")),
                FieldInvalid("price", DomainNegative(BigDecimal("-1.00"))),
                FieldInvalid("price", DomainMaxDecimalPlacesExceeded(2, 3)),
                FieldInvalid("price", DomainMaxWholeDigitsExceeded(10, 11)),
                FieldInvalid("translations", DomainDuplicateKey(Locale.forLanguageTag("es-MX"))),
                FieldInvalid("translations", DomainMalformedLanguageTag("e_s")),
                FieldInvalid(
                    "translations",
                    FieldInvalid("en", ValidationErrors(listOf(FieldInvalid("name", DomainRequired), FieldInvalid("description", DomainRequired))))
                )
            ).toApi()
        )
    }

    @Test
    fun `an entity's event is written as its own family writes it`() {
        val at = Instant.parse("2026-01-01T12:00:00Z")
        val events = listOf(
            Product.create(ProductId.random(), sku = "SKU-1", texts = mapOf("en" to ProductTextInput("Lamp", "A lamp")), attributes = emptyMap(), price = BigDecimal("10.00"), createdAt = at).unwrap()
                .let { event -> EntityEvent.Product(event) to event.toApi() },
            Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap()
                .let { event -> EntityEvent.Attribute(event) to event.toApi() },
            ProductFamily.create(ProductFamilyId.random(), mapOf("en" to ProductTextInput("Lead", "A lead")), listOf(AttributeId.random()), at).unwrap()
                .let { event -> EntityEvent.ProductFamily(event) to event.toApi() },
            Showcase.create(ShowcaseId.random(), ShowcaseName.HOME, emptyList(), at).unwrap()
                .let { event -> EntityEvent.Showcase(event) to event.toApi() },
            Cart.create(CartId.random(), ShopperId.random(), at).let { event -> EntityEvent.Cart(event) to event.toApi() },
            CheckoutCompletionBegan(CheckoutId.random(), sequenceNumber = 1, createdAt = at)
                .let { event -> EntityEvent.Checkout(event) to event.toApi() },
            ReturnRefundFailed(OrderId.random(), sequenceNumber = 1, createdAt = at, ReturnId.random())
                .let { event -> EntityEvent.Order(event) to event.toApi() },
            ReservationHeld(ReservationId.random(), sequenceNumber = 1, createdAt = at)
                .let { event -> EntityEvent.Reservation(event) to event.toApi() }
        )

        events.forEach { (entityEvent, expected) -> assertEquals(expected, entityEvent.toApi()) }
    }

    @Test
    fun `a return whose refund failed says so`() {
        val line = DomainReturnLine(ProductId.random(), quantity = 1, unitPrice = DomainMoney.usd(1000).unwrap())
        val failed = DomainOrderReturn(ReturnId.random(), listOf(line), startedAt = Instant.parse("2026-01-01T12:00:00Z"), ReturnStatus.RefundFailed)

        assertEquals("REFUND_FAILED", failed.toApi().status)
    }

    @Test
    fun `an attribute's cursor is read back, and one the server didn't write isn't`() {
        val cursor = AttributeCursor(Instant.parse("2026-01-01T12:00:00Z"), AttributeId.random())

        assertEquals(cursor, attributeCursor(cursor.toApi()))
        assertNull(attributeCursor("not base64!"))
        assertNull(attributeCursor(encode("yesterday ${AttributeId.random()}")))
    }

    @Test
    fun `a product's attribute that isn't among those given is a bug`() {
        val id = AttributeId.random()
        val attributes = ProductAttributes.parse(mapOf(id to listOf("Blue"))).unwrap()

        val error = assertFailsWith<IllegalStateException> { attributes.toApi(emptyMap(), Locale.LanguageRange.parse("en")) }

        assertEquals("No attribute $id, though attributes are never deleted", error.message)
    }

    @Test
    fun `a paid checkout is completed whether it's read as a checkout or from its history`() {
        val started = Checkout.applyStarted(
            Checkout.create(
                CheckoutId.random(),
                cartId,
                cartVersion = 1,
                reservationId = ReservationId.random(),
                lines = listOf(CheckoutLine(productId, 1, DomainMoney.usd(250).unwrap())),
                expiresAt = at,
                at
            )
        )
        val completing = started.applyEvent(started.beginCompletion(at - 1.minutes).unwrap())
        val completed = completing.applyEvent(checkNotNull(completing.completing).complete(at))

        val version = EntityVersionView.Checkout(completed).toApi(emptyList()) as EntityVersion.Checkout

        assertEquals("COMPLETED", CheckoutView(completed, emptyMap()).toApi(emptyList()).status)
        assertEquals("COMPLETED", version.status)
    }
}
