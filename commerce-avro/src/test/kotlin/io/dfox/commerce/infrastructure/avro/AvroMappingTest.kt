package io.dfox.commerce.infrastructure.avro

import io.dfox.commerce.domain.sales.shopper.ShopperEvent
import io.dfox.commerce.domain.sales.shopper.ShopperCreated
import io.dfox.commerce.domain.sales.shopper.ShopperCartChanged
import io.dfox.commerce.domain.sales.shopper.ShopperCartMerged
import io.dfox.commerce.domain.sales.shopper.ShopperCartReceived
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperLeft
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.ProductFamilyAttributesChanged
import io.dfox.commerce.domain.catalog.family.ProductFamilyValuesChanged
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNames
import io.dfox.commerce.domain.catalog.attribute.AttributeRenamed
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductPhotoAdded
import io.dfox.commerce.domain.catalog.family.ProductFamilyCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductAdded
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductRemoved
import io.dfox.commerce.domain.catalog.family.ProductFamilyTextUpdated
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.ProductJoinedFamily
import io.dfox.commerce.domain.catalog.product.ProductPhotoRemoved
import io.dfox.commerce.domain.catalog.product.ProductPhotosReordered
import io.dfox.commerce.domain.catalog.product.ProductUpdated
import io.dfox.commerce.domain.catalog.showcase.ShowcaseCreated
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductAdded
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductRemoved
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductsReordered
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterDismissed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayFailed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayed
import io.dfox.commerce.domain.operations.deadletter.DismissalReason
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.StockPinned
import io.dfox.commerce.domain.inventory.StockUnpinned
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.ReservationHeld
import io.dfox.commerce.domain.inventory.ReservationPinned
import io.dfox.commerce.domain.inventory.ReservationUnpinned
import io.dfox.commerce.domain.inventory.ReservationCommitted
import io.dfox.commerce.domain.inventory.ReservationReleased
import io.dfox.commerce.domain.inventory.StockCommitted
import io.dfox.commerce.domain.inventory.StockReceived
import io.dfox.commerce.domain.inventory.StockReleased
import io.dfox.commerce.domain.inventory.StockRemoved
import io.dfox.commerce.domain.inventory.StockReserved
import io.dfox.commerce.domain.inventory.StockReturned
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.domain.sales.cart.CartCheckedOut
import io.dfox.commerce.domain.sales.cart.CartExpired
import io.dfox.commerce.domain.sales.cart.CartItemsMerged
import io.dfox.commerce.domain.sales.cart.CartMerged
import io.dfox.commerce.domain.sales.cart.CartOwnerChanged
import io.dfox.commerce.domain.sales.cart.MergedItem
import io.dfox.commerce.domain.sales.cart.CartCheckoutEnded
import io.dfox.commerce.domain.sales.cart.CartCheckoutStarted
import io.dfox.commerce.domain.sales.cart.CartCreated
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartItemProductVersionChanged
import io.dfox.commerce.domain.sales.cart.CartItemQuantityUpdated
import io.dfox.commerce.domain.sales.cart.CartItemRemoved
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleted
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionAbandoned
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.checkout.CheckoutEnded
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStarted
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.order.ReturnLine
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.order.ReturnRefunded
import io.dfox.commerce.domain.sales.order.ReturnRestocked
import io.dfox.commerce.domain.sales.order.ReturnStarted
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.RefundIssued
import io.dfox.commerce.domain.sales.published.RefundRequested
import io.dfox.commerce.domain.sales.published.ReturnAccepted
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.domain.sales.published.SalesLine
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.OperationRecord
import com.github.michaelbull.result.andThen
import java.util.Locale
import kotlin.reflect.KClass
import kotlin.test.Test
import io.dfox.commerce.avro.test.TestMessage as AvroTestMessage
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.avro.Money as AvroMoney
import io.dfox.commerce.avro.payments.RefundSucceeded as AvroRefundSucceeded

class AvroMappingTest {

    // Nanoseconds, which a time must keep to be read back equal
    private val at = Instant.parse("2026-01-01T12:00:00.123456789Z")
    private val productId = ProductId.random()
    private val photoA = PhotoId.random()
    private val photoB = PhotoId.random()
    private val cartId = CartId.random()
    private val checkoutId = CheckoutId.random()
    private val orderId = OrderId.random()
    private val returnId = ReturnId.random()
    private val reservationId = ReservationId.random()
    private val restockId = RestockId.random()
    private val twenty = Money.usd(2000).unwrap()
    private val attributeId = AttributeId.random()
    private val attributes = ProductAttributes.parse(mapOf(attributeId to listOf("Blue", "Red"))).unwrap()
    private val salesLines = listOf(SalesLine(productId, quantity = 2, lineTotal = twenty))
    private val returnLines = listOf(ReturnLine(productId, quantity = 1, unitPrice = twenty))
    private val translations = ProductTranslations.of(
        mapOf(
            ProductTranslations.DEFAULT_LOCALE to ProductText.of("Lamp", "A lamp").unwrap(),
            Locale.forLanguageTag("es-MX") to ProductText.of("Lámpara", "Una lámpara").unwrap()
        )
    ).unwrap()

    /**
     * Writes [event] as a store keeps it, with its type in front of its bytes, and reads it back,
     * which goes through the same encoding as a record on a topic
     */
    private fun <E : Any> AvroMapping<E>.read(event: E): Result<E, EventDecodeFailed> =
        AvroCodec.decodeValue(AvroCodec.encodeValue(toAvro(event))).andThen(::fromAvro)

    /** Every event in [events] is read back as it was written, and there's one of each type in [family] */
    private fun <E : Any> assertReadsBack(mapping: AvroMapping<E>, family: KClass<E>, events: List<E>) {
        events.forEach { event -> assertEquals(event, mapping.read(event).unwrap()) }
        assertEquals(family.sealedSubclasses.toSet(), events.map { it::class }.toSet())
    }

    @Test
    fun `reads back every sales event`() {
        assertReadsBack(
            SalesAvro,
            SalesIntegrationEvent::class,
            listOf(
                SaleRecorded(orderId, salesLines, total = twenty),
                CheckoutPaid(checkoutId, reservationId),
                ReturnAccepted(orderId, returnId, restockId, salesLines),
                RefundRequested(orderId, returnId, captureId = "cap_1", amount = twenty),
                RefundIssued(orderId, returnId, salesLines, amount = twenty)
            )
        )
    }

    @Test
    fun `reads back every inventory and payments event`() {
        assertReadsBack(InventoryAvro, InventoryIntegrationEvent::class, listOf(StockRestocked(restockId)))
        assertReadsBack(
            PaymentsAvro,
            PaymentsIntegrationEvent::class,
            listOf(RefundSucceeded("ref_1", "re_1", Money.usd(1050).unwrap()), RefundRejected("ref_1"))
        )
    }

    @Test
    fun `reads back every cart event`() {
        assertReadsBack(
            CartAvro,
            CartEvent::class,
            listOf(
                CartCreated(cartId, ShopperId.random(), at),
                CartItemAdded(cartId, sequenceNumber = 1, createdAt = at, productId, productVersion = 2, quantity = 3),
                CartItemQuantityUpdated(cartId, sequenceNumber = 2, createdAt = at, productId, quantity = 4),
                CartItemProductVersionChanged(cartId, sequenceNumber = 3, createdAt = at, productId, productVersion = 3),
                CartItemRemoved(cartId, sequenceNumber = 4, createdAt = at, productId),
                CartCheckoutStarted(cartId, sequenceNumber = 5, createdAt = at, checkoutId),
                CartCheckoutEnded(cartId, sequenceNumber = 6, createdAt = at, checkoutId),
                CartCheckedOut(cartId, sequenceNumber = 7, createdAt = at, checkoutId),
                CartExpired(cartId, sequenceNumber = 8, createdAt = at),
                CartOwnerChanged(cartId, sequenceNumber = 9, createdAt = at, ShopperId.random()),
                CartItemsMerged(
                    cartId,
                    sequenceNumber = 10,
                    createdAt = at,
                    from = CartId.random(),
                    items = listOf(MergedItem(productId, productVersion = 2, quantity = 5))
                ),
                CartMerged(cartId, sequenceNumber = 11, createdAt = at, into = CartId.random())
            )
        )
    }

    @Test
    fun `reads back every shopper event`() {
        val shopperId = ShopperId.random()

        assertReadsBack(
            ShopperAvro,
            ShopperEvent::class,
            listOf(
                ShopperCreated(shopperId, createdAt = at, cartId, signedIn = true),
                ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = at, CartId.random()),
                ShopperCartReceived(shopperId, sequenceNumber = 2, createdAt = at, CartId.random(), opened = true),
                ShopperCartMerged(shopperId, sequenceNumber = 3, createdAt = at, CartId.random()),
                ShopperLeft(shopperId, sequenceNumber = 4, createdAt = at, cartId)
            )
        )
    }

    @Test
    fun `reads back every checkout event and end reason`() {
        val started = CheckoutStarted(
            checkoutId,
            createdAt = at,
            cartId,
            cartVersion = 2,
            reservationId,
            lines = listOf(CheckoutLine(productId, 2, twenty)),
            expiresAt = at
        )
        val ended = EndReason.entries.map { reason ->
            CheckoutEnded(checkoutId, sequenceNumber = 2, createdAt = at, reason)
        }

        assertReadsBack(
            CheckoutAvro,
            CheckoutEvent::class,
            listOf(
                started,
                CheckoutCompletionBegan(checkoutId, sequenceNumber = 1, createdAt = at),
                CheckoutCompletionAbandoned(checkoutId, sequenceNumber = 2, createdAt = at),
                CheckoutCompleted(checkoutId, sequenceNumber = 2, createdAt = at, started.reservationId)
            ) + ended
        )
    }

    @Test
    fun `reads back every order event with each translation`() {
        val placed = OrderPlaced(
            orderId,
            createdAt = at,
            cartId,
            lines = listOf(OrderLine(productId, sku("KIT-1"), translations, quantity = 2, unitPrice = twenty, photo = PhotoId.random())),
            captureId = "cap_1"
        )

        assertReadsBack(
            OrderAvro,
            OrderEvent::class,
            listOf(
                placed,
                ReturnStarted(orderId, sequenceNumber = 1, createdAt = at, returnId, returnLines),
                ReturnRestocked(
                    orderId,
                    sequenceNumber = 2,
                    createdAt = at,
                    returnId,
                    captureId = "cap_1",
                    amount = twenty
                ),
                ReturnRefunded(orderId, sequenceNumber = 3, createdAt = at, returnId, refundId = "re_1", returnLines),
                ReturnRefundFailed(orderId, sequenceNumber = 3, createdAt = at, returnId)
            )
        )
    }

    @Test
    fun `reads back every product event`() {
        assertReadsBack(
            ProductAvro,
            ProductEvent::class,
            listOf(
                ProductCreated(
                    productId,
                    createdAt = at,
                    sku("KIT-1"),
                    translations,
                    attributes,
                    price = twenty
                ),
                ProductUpdated(
                    productId,
                    sequenceNumber = 1,
                    createdAt = at,
                    translations,
                    attributes = ProductAttributes.NONE,
                    price = twenty
                ),
                ProductPhotoAdded(productId, sequenceNumber = 2, createdAt = at, photoA),
                ProductPhotoRemoved(productId, sequenceNumber = 3, createdAt = at, photoA),
                ProductPhotosReordered(productId, sequenceNumber = 4, createdAt = at, listOf(photoB, photoA)),
                ProductJoinedFamily(productId, sequenceNumber = 5, createdAt = at, ProductFamilyId.random(), attributes)
            )
        )
    }

    @Test
    fun `reads back every attribute event`() {
        val names = AttributeNames.parse(mapOf("en" to "Color", "es-MX" to "Color")).unwrap()

        assertReadsBack(
            AttributeAvro,
            AttributeEvent::class,
            listOf(
                AttributeCreated(attributeId, createdAt = at, names),
                AttributeRenamed(attributeId, sequenceNumber = 1, createdAt = at, names)
            )
        )
    }

    @Test
    fun `reads back every product family event`() {
        val familyId = ProductFamilyId.random()
        val values = VariantValues.parse(mapOf(attributeId to "Black", AttributeId.random() to "M")).unwrap()

        assertReadsBack(
            ProductFamilyAvro,
            ProductFamilyEvent::class,
            listOf(
                ProductFamilyCreated(familyId, createdAt = at, translations, listOf(AttributeId.random(), attributeId)),
                ProductFamilyTextUpdated(familyId, sequenceNumber = 1, createdAt = at, translations),
                ProductFamilyProductAdded(familyId, sequenceNumber = 2, createdAt = at, productId, values),
                ProductFamilyProductRemoved(familyId, sequenceNumber = 3, createdAt = at, productId),
                ProductFamilyValuesChanged(familyId, sequenceNumber = 4, createdAt = at, productId, values),
                ProductFamilyAttributesChanged(
                    familyId,
                    sequenceNumber = 5,
                    createdAt = at,
                    listOf(attributeId),
                    listOf(FamilyProduct(productId, values))
                )
            )
        )
    }

    @Test
    fun `reads back every showcase event with its products in order`() {
        val showcaseId = ShowcaseId.random()
        val otherProductId = ProductId.random()

        assertReadsBack(
            ShowcaseAvro,
            ShowcaseEvent::class,
            listOf(
                ShowcaseCreated(showcaseId, createdAt = at, ShowcaseName.HOME, listOf(productId, otherProductId)),
                ShowcaseProductAdded(showcaseId, sequenceNumber = 1, createdAt = at, productId),
                ShowcaseProductRemoved(showcaseId, sequenceNumber = 2, createdAt = at, productId),
                ShowcaseProductsReordered(showcaseId, sequenceNumber = 3, createdAt = at, listOf(otherProductId, productId))
            )
        )
    }

    @Test
    fun `reads back every stock event and release reason`() {
        val released = ReleaseReason.entries.map { reason ->
            StockReleased(productId, sequenceNumber = 4, createdAt = at, quantity = 1, reservationId, reason)
        }

        assertReadsBack(
            StockAvro,
            InventoryEvent::class,
            listOf(
                StockReceived(productId, sequenceNumber = 1, createdAt = at, quantity = 5),
                StockRemoved(productId, sequenceNumber = 2, createdAt = at, quantity = 1),
                StockReserved(productId, sequenceNumber = 3, createdAt = at, quantity = 2, reservationId, expiresAt = at + 10.minutes),
                StockReturned(productId, sequenceNumber = 5, createdAt = at, quantity = 1, restockId),
                StockPinned(productId, sequenceNumber = 6, createdAt = at, quantity = 2, reservationId),
                StockUnpinned(productId, sequenceNumber = 7, createdAt = at, quantity = 2, reservationId),
                StockCommitted(productId, sequenceNumber = 8, createdAt = at, quantity = 1, reservationId)
            ) + released
        )
    }

    @Test
    fun `reads back every reservation event and release reason`() {
        val released = ReleaseReason.entries.map { reason ->
            ReservationReleased(reservationId, sequenceNumber = 5, createdAt = at, reason)
        }
        val requested = Reservation.request(
            ReservationRequest(
                reservationId,
                holder = cartId.toString(),
                lines = listOf(ReservationLine(productId, 2), ReservationLine(ProductId.random(), 1)),
                expiresAt = at + 10.minutes
            ),
            at
        )

        assertReadsBack(
            ReservationAvro,
            ReservationEvent::class,
            listOf(
                requested,
                ReservationHeld(reservationId, sequenceNumber = 1, createdAt = at),
                ReservationPinned(reservationId, sequenceNumber = 2, createdAt = at),
                ReservationUnpinned(reservationId, sequenceNumber = 3, createdAt = at),
                ReservationCommitted(reservationId, sequenceNumber = 4, createdAt = at)
            ) + released
        )
    }

    @Test
    fun `reads back every dead letter event with or without the events type`() {
        val deadLetterId = DeadLetterId.random()
        // A record that couldn't be read has no type
        val deadLettered = listOf("ReturnAccepted", null).map { eventType ->
            DeadLetter.create(
                deadLetterId,
                subscription = "inventory-from-sales",
                source = "sales",
                position = "1@42",
                key = "order-1",
                eventType,
                reason = "InventoryRefused",
                attempts = 10,
                at = at
            )
        }

        assertReadsBack(
            DeadLetterAvro,
            DeadLetterEvent::class,
            deadLettered + listOf(
                DeadLetterReplayFailed(deadLetterId, sequenceNumber = 1, createdAt = at, reason = "Can't be read"),
                DeadLetterReplayed(deadLetterId, sequenceNumber = 2, createdAt = at),
                DeadLetterDismissed(deadLetterId, sequenceNumber = 2, createdAt = at, reason = DismissalReason.of("Refunded by hand").unwrap())
            )
        )
    }

    @Test
    fun `reads back every payment event and each reason for failing`() {
        val errors: List<PaymentError> = DeclineReason.entries.map(::PaymentDeclined) + listOf(
            InvalidPaymentMethod("tok_bad"),
            PaymentUnavailable,
            AuthorizationNotFound("auth_1"),
            AuthorizationClosed("auth_1"),
            CaptureNotFound("cap_1"),
            RefundExceedsCapture("cap_1", refundable = twenty, requested = Money.usd(2500).unwrap()),
            RefundRefused("cap_1")
        )
        // The reference and authorization are only known for some failures
        val failed = errors.map { error ->
            PaymentFailed(sequenceNumber = 5, createdAt = at, reference = null, idempotencyKey = "key_5", authorizationId = null, error = error)
        }

        assertReadsBack(
            PaymentWebhookAvro,
            PaymentEvent::class,
            listOf(
                PaymentAuthorized(
                    1,
                    createdAt = at,
                    reference = "ref_1",
                    idempotencyKey = "key_1",
                    authorizationId = "auth_1",
                    amount = twenty,
                    method = PaymentMethod("pm_card_visa")
                ),
                PaymentCaptured(2, createdAt = at, reference = "ref_1", idempotencyKey = "key_2", authorizationId = "auth_1", captureId = "cap_1", amount = twenty),
                PaymentVoided(3, createdAt = at, reference = "ref_1", idempotencyKey = "key_3", authorizationId = "auth_1"),
                PaymentRefunded(4, createdAt = at, reference = "ref_1", idempotencyKey = "key_4", captureId = "cap_1", refundId = "re_1", amount = twenty),
                PaymentFailed(5, createdAt = at, reference = "ref_1", idempotencyKey = "key_5", authorizationId = "auth_1", error = PaymentUnavailable)
            ) + failed
        )
        assertEquals(PaymentError::class.sealedSubclasses.toSet(), errors.map { it::class }.toSet())
    }

    @Test
    fun `reads back an operation with or without a stack trace`() {
        val reported = OperationRecord(type = "CartRefused", level = "WARN", source = "cart", payload = "{}", stackTrace = null)
        val failed = reported.copy(type = "CheckoutExpiryFailed", level = "ERROR", stackTrace = "java.lang.IllegalStateException")

        assertEquals(reported, OperationAvro.read(reported).unwrap())
        assertEquals(failed, OperationAvro.read(failed).unwrap())
    }

    @Test
    fun `keeps money to its currency's places`() {
        val record = SalesAvro.toAvro(SaleRecorded(orderId, salesLines, total = twenty)) as io.dfox.commerce.avro.sales.SaleRecorded

        assertEquals("20.00", record.total.amount)
        assertEquals("USD", record.total.currency)
    }

    @Test
    fun `refuses money the domain would refuse`() {
        val record = AvroRefundSucceeded.newBuilder()
            .setReference("ref_1")
            .setRefundId("re_1")
            .setAmount(AvroMoney.newBuilder().setAmount("10.001").setCurrency("USD").build())
            .build()

        assertEquals(true, PaymentsAvro.fromAvro(record).getError()?.reason?.startsWith("Invalid money 10.001 USD"))
    }

    @Test
    fun `refuses a record of another family`() {
        val record = InventoryAvro.toAvro(StockRestocked(restockId))

        assertEquals(
            EventDecodeFailed("Unknown event io.dfox.commerce.avro.inventory.StockRestocked"),
            SalesAvro.fromAvro(record).getError()
        )
    }

    @Test
    fun `every family refuses a record of a type it doesn't have`() {
        val other = AvroTestMessage.newBuilder().setKey("a").setText("a1").build()
        val families = listOf(
            AttributeAvro,
            CartAvro,
            CheckoutAvro,
            DeadLetterAvro,
            InventoryAvro,
            OperationAvro,
            OrderAvro,
            PaymentWebhookAvro,
            PaymentsAvro,
            ProductAvro,
            ProductFamilyAvro,
            ReservationAvro,
            SalesAvro,
            ShowcaseAvro,
            StockAvro
        )

        families.forEach { family ->
            assertEquals(EventDecodeFailed("Unknown event io.dfox.commerce.avro.test.TestMessage"), family.fromAvro(other).getError())
        }
    }

    @Test
    fun `something that isn't a record is named by its class`() {
        assertEquals(EventDecodeFailed("Unknown event java.lang.String"), CartAvro.fromAvro("a").getError())
    }
}
