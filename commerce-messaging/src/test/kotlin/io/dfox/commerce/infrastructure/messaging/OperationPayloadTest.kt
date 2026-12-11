package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict
import io.dfox.commerce.domain.catalog.family.DuplicateVariant
import io.dfox.commerce.domain.catalog.family.InvalidProductFamilyAttributes
import io.dfox.commerce.domain.catalog.family.InvalidProductFamilyText
import io.dfox.commerce.domain.catalog.family.ProductAlreadyInFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyAlreadyExists
import io.dfox.commerce.domain.catalog.family.ProductFamilyError
import io.dfox.commerce.domain.catalog.family.ProductFamilyFull
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.ProductNotInFamily
import io.dfox.commerce.domain.catalog.family.VariantAttributesMismatch
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.family.VariantValuesMissing
import io.dfox.commerce.domain.catalog.photo.PhotoError
import io.dfox.commerce.domain.catalog.photo.PhotoTooLarge
import io.dfox.commerce.domain.catalog.photo.PhotoType
import io.dfox.commerce.domain.catalog.photo.UnsupportedPhotoType
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.PhotoAlreadyAdded
import io.dfox.commerce.domain.catalog.product.PhotoLimitReached
import io.dfox.commerce.domain.catalog.product.PhotoNotOnProduct
import io.dfox.commerce.domain.catalog.product.PhotoOrderMismatch
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.product.ProductError
import io.dfox.commerce.domain.catalog.product.ProductInAnotherFamily
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.showcase.DuplicateShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ProductAlreadyShown
import io.dfox.commerce.domain.catalog.showcase.ProductNotShown
import io.dfox.commerce.domain.catalog.showcase.ShowcaseAlreadyExists
import io.dfox.commerce.domain.catalog.showcase.ShowcaseError
import io.dfox.commerce.domain.catalog.showcase.ShowcaseFull
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseOrderMismatch
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationAlreadyExists
import io.dfox.commerce.domain.inventory.ReservationBeingBought
import io.dfox.commerce.domain.inventory.ReservationClosed
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationNotFound
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.inventory.ReservationVersionConflict
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.StockLimitExceeded
import io.dfox.commerce.domain.inventory.StockShortage
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterAlreadyExists
import io.dfox.commerce.domain.operations.deadletter.DeadLetterClosed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterError
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import io.dfox.commerce.domain.operations.deadletter.DeadLetterVersionConflict
import io.dfox.commerce.domain.operations.deadletter.EarlierDeadLetterWaiting
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.payments.RefundRepositoryError
import io.dfox.commerce.domain.sales.cart.CartAlreadyExists
import io.dfox.commerce.domain.sales.cart.CartError
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperVersionConflict
import io.dfox.commerce.domain.sales.cart.CartAlreadyMerged
import io.dfox.commerce.domain.sales.cart.CartAlreadyOwned
import io.dfox.commerce.domain.sales.cart.CartNotExpired
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.cart.CheckoutInProgress
import io.dfox.commerce.domain.sales.cart.InvalidQuantity
import io.dfox.commerce.domain.sales.cart.ItemNotInCart
import io.dfox.commerce.domain.sales.cart.ProductVersionNotNewer
import io.dfox.commerce.domain.sales.cart.QuantityLimitExceeded
import io.dfox.commerce.domain.sales.checkout.CheckoutAlreadyExists
import io.dfox.commerce.domain.sales.checkout.CheckoutClosed
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleting
import io.dfox.commerce.domain.sales.checkout.CheckoutError
import io.dfox.commerce.domain.sales.checkout.CheckoutNotExpired
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.order.InvalidReturnQuantity
import io.dfox.commerce.domain.sales.order.NothingToReturn
import io.dfox.commerce.domain.sales.order.OrderAlreadyExists
import io.dfox.commerce.domain.sales.order.OrderError
import io.dfox.commerce.domain.sales.order.OrderNotFound
import io.dfox.commerce.domain.sales.order.OrderVersionConflict
import io.dfox.commerce.domain.sales.order.ProductNotInOrder
import io.dfox.commerce.domain.sales.order.ReturnAlreadyStarted
import io.dfox.commerce.domain.sales.order.ReturnExceedsPurchase
import io.dfox.commerce.domain.sales.order.ReturnNotFound
import io.dfox.commerce.domain.sales.order.ReturnRequestReused
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.order.UnexpectedReturnStatus
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.backoffice.AdminServiceError
import io.dfox.commerce.service.backoffice.AdminServiceEvent
import io.dfox.commerce.service.backoffice.DeadLetterServiceError
import io.dfox.commerce.service.backoffice.DeadLetterServiceEvent
import io.dfox.commerce.service.backoffice.DeadLettersReplayed
import io.dfox.commerce.service.backoffice.EntityHistoryServiceError
import io.dfox.commerce.service.backoffice.EntityRef
import io.dfox.commerce.service.backoffice.ReplayRunView
import io.dfox.commerce.service.backoffice.SalesRebuilt
import io.dfox.commerce.service.backoffice.SearchRebuilt
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError
import io.dfox.commerce.service.catalog.photo.PhotoServiceError
import io.dfox.commerce.service.catalog.photo.PhotoServiceEvent
import io.dfox.commerce.service.catalog.photo.PhotoUploaded
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError
import io.dfox.commerce.service.inventory.InventoryServiceError
import io.dfox.commerce.service.payments.RefundServiceError
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.service.sales.cart.CartServiceEvent
import io.dfox.commerce.service.sales.cart.CartsExpired
import io.dfox.commerce.service.sales.cart.ShoppersLeft
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError
import io.dfox.commerce.service.sales.checkout.CheckoutServiceEvent
import io.dfox.commerce.service.sales.checkout.CheckoutsExpired
import io.dfox.commerce.service.sales.checkout.CompletionsRecovered
import io.dfox.commerce.service.sales.order.ReturnServiceError
import io.dfox.commerce.validation.DuplicateKey
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.MalformedLanguageTag
import io.dfox.commerce.validation.MaxDecimalPlacesExceeded
import io.dfox.commerce.validation.MaxLengthExceeded
import io.dfox.commerce.validation.MaxWholeDigitsExceeded
import io.dfox.commerce.validation.MissingKey
import io.dfox.commerce.validation.Negative
import io.dfox.commerce.validation.NoLanguage
import io.dfox.commerce.validation.PatternMismatch
import io.dfox.commerce.validation.Required
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.ValidationErrors
import java.math.BigDecimal
import java.util.Locale
import kotlin.reflect.KClass
import kotlin.reflect.full.memberProperties
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.domain.catalog.product.ProductNotFound as RepositoryProductNotFound
import io.dfox.commerce.domain.catalog.showcase.ShowcaseNotFound as RepositoryShowcaseNotFound
import io.dfox.commerce.domain.inventory.InsufficientStock as DomainInsufficientStock

/**
 * Every error, service event and failure, as the operations topic holds it. Nothing but Jackson
 * reads most of their properties, as it writes them there, so this checks that each one has an
 * example, and that each example carries every property it has.
 */
class OperationPayloadTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productId = ProductId.random()
    private val shopperId = ShopperId.random()
    private val cartId = CartId.random()
    private val checkoutId = CheckoutId.random()
    private val orderId = OrderId.random()
    private val returnId = ReturnId.random()
    private val familyId = ProductFamilyId.random()
    private val showcaseId = ShowcaseId.random()
    private val attributeId = AttributeId.random()
    private val reservationId = ReservationId.random()
    private val deadLetterId = DeadLetterId.random()
    private val photoId = PhotoId.random()
    private val usd = Money.usd(1000).unwrap()
    private val black = VariantValues.parse(mapOf(attributeId to "Black")).unwrap()
    private val shortage = ProductShortage(productId, ProductTranslations.default("Lamp", "A lamp").unwrap(), requested = 2, available = 1)
    private val cause = IllegalStateException("Store unreachable")

    /** Every class in [family] that isn't itself a family, which is what can be written */
    private fun casesOf(family: KClass<*>): Set<KClass<*>> =
        family.sealedSubclasses.flatMap { case -> if (case.isSealed) casesOf(case) else listOf(case) }.toSet()

    /** There's one of [examples] for each case of [family], and each is written with every property it has */
    private fun assertWritten(family: KClass<*>, examples: List<Any>) {
        assertEquals(casesOf(family), examples.map { it::class }.toSet(), family.simpleName)
        examples.forEach { example ->
            val payload = JsonMessages.mapper.readTree(JsonMessages.operation(example, source = "test").payload)
            example::class.memberProperties.forEach { property ->
                assertTrue(payload.has(property.name), "${example::class.simpleName} is written without ${property.name}: $payload")
            }
        }
    }

    @Test
    fun `every cart, checkout and order error is written with what it says`() {
        assertWritten(
            CartError::class,
            listOf(
                InvalidQuantity(0),
                QuantityLimitExceeded(productId, existingQuantity = 2, requestedQuantity = Int.MAX_VALUE),
                ItemNotInCart(productId),
                ProductVersionNotNewer(productId, currentVersion = 2, requestedVersion = 1),
                CheckoutInProgress(checkoutId),
                CartNotExpired(cartId, expiresAt = at),
                CartAlreadyExists(cartId),
                CartNotFound(cartId),
                CartVersionConflict(cartId, currentVersion = 2, sequenceNumber = 2),
                CartAlreadyOwned(cartId, shopperId),
                CartAlreadyMerged(cartId)
            )
        )
        assertWritten(
            CheckoutError::class,
            listOf(
                CheckoutCompleting(checkoutId),
                CheckoutClosed(CheckoutStatus.Completed),
                CheckoutNotExpired(checkoutId, expiresAt = at),
                CheckoutAlreadyExists(checkoutId),
                CheckoutNotFound(checkoutId),
                CheckoutVersionConflict(checkoutId, currentVersion = 1, sequenceNumber = 1)
            )
        )
        assertWritten(
            OrderError::class,
            listOf(
                NothingToReturn(orderId),
                InvalidReturnQuantity(productId, 0),
                ProductNotInOrder(productId),
                ReturnExceedsPurchase(productId, returnable = 1, requested = 2),
                ReturnAlreadyStarted(returnId),
                ReturnRequestReused(returnId),
                ReturnNotFound(returnId),
                UnexpectedReturnStatus(returnId, ReturnStatus.Started),
                OrderAlreadyExists(orderId),
                OrderNotFound(orderId),
                OrderVersionConflict(orderId, currentVersion = 1, sequenceNumber = 1)
            )
        )
    }

    @Test
    fun `every catalog error is written with what it says`() {
        assertWritten(
            ProductError::class,
            listOf(
                ProductAlreadyExists(productId),
                RepositoryProductNotFound(productId),
                DuplicateSku(sku("LAMP-1")),
                ProductVersionConflict(productId, currentVersion = 1, sequenceNumber = 1),
                PhotoAlreadyAdded(productId, photoId),
                PhotoLimitReached(productId, maxPhotos = 8),
                PhotoNotOnProduct(productId, photoId),
                PhotoOrderMismatch(productId, photos = listOf(photoId), requested = emptyList()),
                ProductInAnotherFamily(productId, familyId)
            )
        )
        assertWritten(
            ProductFamilyError::class,
            listOf(
                ProductFamilyAlreadyExists(familyId),
                ProductFamilyNotFound(familyId),
                ProductFamilyVersionConflict(familyId, currentVersion = 1, sequenceNumber = 1),
                InvalidProductFamilyText(listOf(FieldInvalid("translations", Required))),
                InvalidProductFamilyAttributes(emptyList(), maxAttributes = 3),
                ProductAlreadyInFamily(familyId, productId, black),
                ProductNotInFamily(familyId, productId),
                ProductFamilyFull(familyId, maxProducts = 100),
                VariantAttributesMismatch(familyId, attributes = listOf(attributeId), requested = emptySet()),
                DuplicateVariant(familyId, productId, black),
                VariantValuesMissing(familyId, productId, attributes = setOf(attributeId))
            )
        )
        assertWritten(
            ShowcaseError::class,
            listOf(
                ShowcaseAlreadyExists(showcaseId),
                RepositoryShowcaseNotFound(showcaseId),
                DuplicateShowcaseName(ShowcaseName.HOME),
                ShowcaseVersionConflict(showcaseId, currentVersion = 1, sequenceNumber = 1),
                ProductAlreadyShown(showcaseId, productId),
                ShowcaseFull(showcaseId, maxProducts = 12),
                ProductNotShown(showcaseId, productId),
                ShowcaseOrderMismatch(showcaseId, products = listOf(productId), requested = emptyList())
            )
        )
        assertWritten(
            AttributeError::class,
            listOf(AttributeAlreadyExists(attributeId), AttributeNotFound(attributeId), AttributeVersionConflict(attributeId, currentVersion = 1, sequenceNumber = 1))
        )
        assertWritten(PhotoError::class, listOf(UnsupportedPhotoType, PhotoTooLarge(size = 20_000_000, maxSize = 10_000_000)))
    }

    @Test
    fun `every inventory, payment and dead letter error is written with what it says`() {
        val reservation = Reservation.applyRequested(
            Reservation.request(ReservationRequest(reservationId, holder = "cart-1", lines = listOf(ReservationLine(productId, 1)), expiresAt = at + 10.minutes), at)
        )
        assertWritten(
            InventoryError::class,
            listOf(
                InvalidStockQuantity(0),
                StockLimitExceeded(productId, onHand = 10, received = Int.MAX_VALUE),
                DomainInsufficientStock(listOf(StockShortage(productId, requested = 2, available = 1))),
                StockAlreadyReturned(RestockId.random()),
                ReservationNotFound(reservationId),
                ReservationClosed(ReservationStatus.Committed),
                ReservationBeingBought(reservationId),
                ActiveReservationExists(reservation),
                ReservationAlreadyExists(reservationId),
                ReservationVersionConflict(reservationId, currentVersion = 1, sequenceNumber = 1)
            )
        )
        assertWritten(
            PaymentError::class,
            listOf(
                PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS),
                InvalidPaymentMethod("pm_card_unknown"),
                PaymentUnavailable,
                AuthorizationNotFound("auth-1"),
                AuthorizationClosed("auth-1"),
                CaptureNotFound("capture-1"),
                RefundExceedsCapture("capture-1", refundable = usd, requested = Money.usd(2000).unwrap()),
                RefundRefused("capture-1")
            )
        )
        assertWritten(RefundRepositoryError::class, listOf(RefundAlreadyRecorded("return-1")))
        assertWritten(
            DeadLetterError::class,
            listOf(
                DeadLetterClosed(DeadLetterStatus.Replayed(at)),
                EarlierDeadLetterWaiting(deadLetterId),
                DeadLetterAlreadyExists(deadLetterId),
                DeadLetterNotFound(deadLetterId),
                DeadLetterVersionConflict(deadLetterId, currentVersion = 1, sequenceNumber = 1)
            )
        )
    }

    @Test
    fun `every validation error is written with what it says`() {
        assertWritten(
            ValidationError::class,
            listOf(
                FieldInvalid("name", Required),
                ValidationErrors(listOf(Required)),
                MaxLengthExceeded(expected = 100, actual = 101),
                Required,
                PatternMismatch(expected = "\\S+", actual = "has space"),
                Negative(BigDecimal("-1.00")),
                MaxDecimalPlacesExceeded(expected = 2, actual = 3),
                MaxWholeDigitsExceeded(expected = 10, actual = 11),
                MissingKey(Locale.ENGLISH),
                DuplicateKey(Locale.ENGLISH),
                NoLanguage(Locale.ROOT),
                MalformedLanguageTag("e_s"),
                InvalidUuid("not-a-uuid")
            )
        )
    }

    @Test
    fun `every service's errors are written with what they say`() {
        assertWritten(
            CartServiceError::class,
            listOf(
                CartServiceError.CartRefused(CartNotFound(cartId)),
                CartServiceError.ShopperRefused(ShopperVersionConflict(shopperId, currentVersion = 2, sequenceNumber = 2)),
                CartServiceError.NoCart(shopperId),
                CartServiceError.ProductNotFound(productId),
                CartServiceError.ProductVersionNotFound(productId, productVersion = 3),
                CartServiceError.InsufficientStock(listOf(shortage)),
                CartServiceError.ProductsNotFound(cartId, setOf(productId)),
                CartServiceError.CartExpiryFailed(at, cause),
                CartServiceError.ShopperLeaveFailed(at, shopperId, cause)
            )
        )
        assertWritten(
            CheckoutServiceError::class,
            listOf(
                CheckoutServiceError.CartRefused(CartNotFound(cartId)),
                CheckoutServiceError.NoCart(shopperId),
                CheckoutServiceError.CheckoutRefused(CheckoutNotFound(checkoutId)),
                CheckoutServiceError.PaymentRefused(PaymentUnavailable),
                CheckoutServiceError.CartEmpty(cartId),
                CheckoutServiceError.CheckoutStarting(cartId),
                CheckoutServiceError.InsufficientStock(listOf(shortage)),
                CheckoutServiceError.ProductsNotFound(cartId, setOf(productId)),
                CheckoutServiceError.PaidCheckoutNotCompleting(checkoutId, CheckoutStatus.Active),
                CheckoutServiceError.CheckoutExpiryFailed(at, cause),
                CheckoutServiceError.CompletionRecoveryFailed(at, cause)
            )
        )
        assertWritten(
            AdminServiceError::class,
            listOf(
                AdminServiceError.ProductRefused(RepositoryProductNotFound(productId)),
                AdminServiceError.FamilyRefused(ProductFamilyNotFound(familyId)),
                AdminServiceError.AttributeRefused(AttributeNotFound(attributeId)),
                AdminServiceError.InventoryRefused(InvalidStockQuantity(0)),
                AdminServiceError.InvalidProduct(listOf(FieldInvalid("sku", Required))),
                AdminServiceError.InvalidAttribute(listOf(FieldInvalid("names", Required))),
                AdminServiceError.AttributesNotFound(setOf(attributeId)),
                AdminServiceError.PhotosNotFound(setOf(photoId)),
                AdminServiceError.InsufficientStock(listOf(shortage))
            )
        )
        assertWritten(
            ProductFamilyServiceError::class,
            listOf(
                ProductFamilyServiceError.FamilyRefused(ProductFamilyNotFound(familyId)),
                ProductFamilyServiceError.ProductRefused(RepositoryProductNotFound(productId)),
                ProductFamilyServiceError.InvalidValues(listOf(FieldInvalid("values", Required))),
                ProductFamilyServiceError.InvalidProduct(listOf(FieldInvalid("sku", Required))),
                ProductFamilyServiceError.SkuNotFound("LAMP-1"),
                ProductFamilyServiceError.AttributesNotFound(setOf(attributeId))
            )
        )
        assertWritten(
            ShowcaseServiceError::class,
            listOf(
                ShowcaseServiceError.ShowcaseRefused(ProductAlreadyShown(showcaseId, productId)),
                ShowcaseServiceError.ShowcaseNotFound(ShowcaseName.HOME),
                ShowcaseServiceError.ProductNotFound(productId)
            )
        )
        val deadLetter = DeadLetter.applyCreate(
            DeadLetter.create(deadLetterId, "inventory-from-sales", "sales", "0@1", "order-1", eventType = null, reason = "Refused", attempts = 10, at = at)
        )
        assertWritten(
            DeadLetterServiceError::class,
            listOf(
                DeadLetterServiceError.DeadLetterRefused(DeadLetterNotFound(deadLetterId)),
                DeadLetterServiceError.InvalidDismissalReason(FieldInvalid("reason", Required)),
                DeadLetterServiceError.ReplayFailed(deadLetter, "Refused")
            )
        )
        assertWritten(
            EntityHistoryServiceError::class,
            listOf(EntityHistoryServiceError.EntityNotFound(EntityRef.Cart(cartId)), EntityHistoryServiceError.VersionNotFound(EntityRef.Cart(cartId), version = 3))
        )
        assertWritten(PhotoServiceError::class, listOf(PhotoServiceError.PhotoRefused(UnsupportedPhotoType)))
        assertWritten(InventoryServiceError::class, listOf(InventoryServiceError.InventoryRefused(InvalidStockQuantity(0))))
        assertWritten(RefundServiceError::class, listOf(RefundServiceError.PaymentRefused(PaymentUnavailable)))
        assertWritten(ReturnServiceError::class, listOf(ReturnServiceError.OrderRefused(NothingToReturn(orderId))))
    }

    @Test
    fun `every service's events are written with what they say`() {
        assertWritten(CartServiceEvent::class, listOf(CartsExpired(at, expired = 2), ShoppersLeft(at, left = 1)))
        assertWritten(CheckoutServiceEvent::class, listOf(CheckoutsExpired(at, expired = 2), CompletionsRecovered(at, completed = 1, abandoned = 1)))
        assertWritten(AdminServiceEvent::class, listOf(SalesRebuilt(at, orders = 3), SearchRebuilt(at, products = 40)))
        assertWritten(DeadLetterServiceEvent::class, listOf(DeadLettersReplayed(at, "inventory-from-sales", ReplayRunView(replayed = 1, failed = 0, skipped = 0))))
        assertWritten(PhotoServiceEvent::class, listOf(PhotoUploaded(at, photoId, PhotoType.PNG, size = 1000)))
    }

    @Test
    fun `what a subscription and the log report is written with what it says`() {
        val record = LogRecord(log = "sales", position = PartitionOffset(0, 1), key = "order-1", Ok("event"), correlationId = null)
        val reports = listOf(
            SubscriptionHandlerFailed(at, "inventory-from-sales", record, cause),
            SubscriptionRunFailed(at, "inventory-from-sales", cause),
            DeadLetterRecordFailed(at, "inventory-from-sales", record, cause),
            EventDeadLettered(at, group = "inventory-from-sales", record, attempts = 10, lastError = "Refused"),
            EventDecodeFailed("Unknown event")
        )

        reports.forEach { report ->
            val payload = JsonMessages.mapper.readTree(JsonMessages.operation(report, source = "test").payload)
            report::class.memberProperties.forEach { property ->
                assertTrue(payload.has(property.name), "${report::class.simpleName} is written without ${property.name}: $payload")
            }
        }
    }
}
