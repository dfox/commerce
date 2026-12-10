package io.dfox.commerce.api

import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.ProductFamilyAttributesChanged
import io.dfox.commerce.domain.catalog.family.ProductFamilyValuesChanged
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseCreated
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductAdded
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductRemoved
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductsReordered
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNames
import io.dfox.commerce.domain.catalog.attribute.AttributeRenamed
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationCommitted
import io.dfox.commerce.domain.inventory.ReservationHeld
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationPinned
import io.dfox.commerce.domain.inventory.ReservationReleased
import io.dfox.commerce.domain.inventory.ReservationRequested
import io.dfox.commerce.domain.inventory.ReservationUnpinned
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.service.backoffice.EntityVersionView
import io.dfox.commerce.service.backoffice.RecordView
import io.dfox.commerce.service.Actor as ServiceActor
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductUpdated
import io.dfox.commerce.domain.catalog.product.ProductPhotoAdded
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductAdded
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductRemoved
import io.dfox.commerce.domain.catalog.family.ProductFamilyTextUpdated
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.ProductJoinedFamily
import io.dfox.commerce.domain.catalog.product.ProductPhotoRemoved
import io.dfox.commerce.domain.catalog.product.ProductPhotosReordered
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.StockCommitted
import io.dfox.commerce.domain.inventory.StockPinned
import io.dfox.commerce.domain.inventory.StockReceived
import io.dfox.commerce.domain.inventory.StockReleased
import io.dfox.commerce.domain.inventory.StockRemoved
import io.dfox.commerce.domain.inventory.StockReserved
import io.dfox.commerce.domain.inventory.StockReturned
import io.dfox.commerce.domain.inventory.StockUnpinned
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.CaptureNotFound
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.domain.sales.cart.CartCheckedOut
import io.dfox.commerce.domain.sales.cart.CartExpired
import io.dfox.commerce.domain.sales.cart.CartItemsMerged
import io.dfox.commerce.domain.sales.cart.CartMerged
import io.dfox.commerce.domain.sales.cart.CartOwnerChanged
import io.dfox.commerce.domain.sales.cart.MergedItem
import io.dfox.commerce.domain.sales.cart.CartCheckoutEnded
import io.dfox.commerce.domain.sales.cart.CartCheckoutStarted
import io.dfox.commerce.domain.sales.cart.CartCreated
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartItemProductVersionChanged
import io.dfox.commerce.domain.sales.cart.CartItemQuantityUpdated
import io.dfox.commerce.domain.sales.cart.CartItemRemoved
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleted
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionAbandoned
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.checkout.CheckoutEnded
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStarted
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.order.ReturnRefunded
import io.dfox.commerce.domain.sales.order.ReturnRestocked
import io.dfox.commerce.domain.sales.order.ReturnStarted
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.http.commerceObjectMapper
import java.nio.file.Path
import kotlin.io.path.createParentDirectories
import kotlin.io.path.invariantSeparatorsPathString
import kotlin.io.path.writeText
import kotlin.reflect.KClass
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.Money as DomainMoney
import io.dfox.commerce.domain.sales.order.OrderLine as DomainOrderLine
import io.dfox.commerce.domain.sales.order.ReturnLine as DomainReturnLine

/**
 * The frontend keeps its own copy of the wire types that it switches on, and nothing in either
 * compiler compares the two. So this writes an example of every case, as the server writes it, into
 * a TypeScript file typed by the frontend's copies, and Gradle's checkFrontendMirrors type checks
 * it. A case, field or value the frontend doesn't know of fails there, as does a case the frontend
 * has that the server never sends.
 */
class FrontendMirrorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productId = ProductId.random()
    private val photoId = PhotoId.random()
    private val cartId = CartId.random()
    private val checkoutId = CheckoutId.random()
    private val orderId = OrderId.random()
    private val returnId = ReturnId.random()
    private val reservationId = ReservationId.random()
    private val restockId = RestockId.random()
    private val twenty = DomainMoney.usd(2000).unwrap()
    private val translations = ProductTranslations.of(
        mapOf(ProductTranslations.DEFAULT_LOCALE to ProductText.of("Lamp", "A lamp").unwrap())
    ).unwrap()
    private val returnLines = listOf(DomainReturnLine(productId, quantity = 1, unitPrice = twenty))
    private val attributeId = AttributeId.random()
    private val showcaseId = ShowcaseId.random()
    private val familyId = ProductFamilyId.random()
    private val variantValues = VariantValues.parse(mapOf(attributeId to "Black")).unwrap()
    private val productJoinedFamily = ProductJoinedFamily(
        productId,
        sequenceNumber = 1,
        createdAt = at,
        familyId,
        attributes = ProductAttributes.NONE.withValues(variantValues)
    )
    private val familyCreated = ProductFamilyCreated(familyId, createdAt = at, translations, listOf(attributeId))
    private val familyProductAdded = ProductFamilyProductAdded(
        familyId,
        sequenceNumber = 1,
        createdAt = at,
        productId,
        variantValues
    )
    private val names = AttributeNames.parse(mapOf("en" to "Color")).unwrap()
    private val reservationLines = listOf(ReservationLine(productId, quantity = 2))
    private val productCreated = ProductCreated(
        productId,
        createdAt = at,
        Sku.of("KIT-1").unwrap(),
        translations,
        attributes = ProductAttributes.NONE,
        price = twenty
    )
    private val checkoutStarted = CheckoutStarted(
        checkoutId,
        createdAt = at,
        cartId,
        cartVersion = 2,
        reservationId,
        lines = listOf(CheckoutLine(productId, 2, twenty)),
        expiresAt = at + 10.minutes
    )
    private val orderPlaced = OrderPlaced(
        orderId,
        createdAt = at,
        cartId,
        lines = listOf(
            DomainOrderLine(productId, Sku.of("KIT-1").unwrap(), translations, quantity = 2, unitPrice = twenty, photo = photoId)
        ),
        captureId = "cap_1"
    )

    private val apiErrors: List<ApiError> = DeclineReason.entries.map { reason -> ApiError.PaymentDeclined(reason.name) } +
        listOf(
            ApiError.InvalidQuantity(0),
            ApiError.QuantityLimitExceeded(existingQuantity = 8, requestedQuantity = 5),
            ApiError.InsufficientStock(listOf(ApiError.Shortage(productId.value, name = "Lamp", available = 1))),
            ApiError.CartChanged,
            ApiError.CartEmpty,
            ApiError.CheckoutInProgress,
            ApiError.ChangesAlreadyAcknowledged,
            ApiError.InvalidProductVersion,
            ApiError.CheckoutCompleted,
            ApiError.CheckoutCancelled,
            ApiError.CheckoutExpired,
            ApiError.InvalidPaymentMethod,
            ApiError.PaymentUnavailable,
            ApiError.ProductsNotFound(listOf(productId.value)),
            ApiError.InvalidProduct(listOf(FieldProblem.Required("sku"))),
            ApiError.DuplicateSku("KIT-1"),
            ApiError.ProductChanged,
            ApiError.InvalidAttribute(listOf(FieldProblem.MissingKey("names", expected = "en"))),
            ApiError.AttributeChanged,
            ApiError.AttributesNotFound(listOf(Uuid.random())),
            ApiError.UnsupportedPhotoType,
            ApiError.PhotoTooLarge(maxSize = 5242880),
            ApiError.PhotosNotFound(listOf(Uuid.random())),
            ApiError.PhotoAlreadyAdded,
            ApiError.PhotoLimitReached(maxPhotos = 8),
            ApiError.PhotoNotOnProduct,
            ApiError.InvalidPhotoOrder,
            ApiError.ProductNotFound(Uuid.random()),
            ApiError.ShowcaseChanged,
            ApiError.ProductAlreadyShown,
            ApiError.ShowcaseFull(maxProducts = 8),
            ApiError.ProductNotShown,
            ApiError.InvalidShowcaseOrder,
            ApiError.InvalidFamily(listOf(FieldProblem.MissingKey("translations", expected = "en"))),
            ApiError.FamilyChanged,
            ApiError.InvalidFamilyAttributes(maxAttributes = 4),
            ApiError.FamilyFull(maxProducts = 100),
            ApiError.DuplicateVariant(Uuid.random()),
            ApiError.VariantValuesMissing(listOf(Uuid.random())),
            ApiError.ProductAlreadyInFamily,
            ApiError.ProductInAnotherFamily,
            ApiError.SkuNotFound("NONE"),
            ApiError.OrderChanged,
            ApiError.NothingToReturn,
            ApiError.ReturnRequestReused,
            ApiError.ReturnExceedsPurchase(productId.value, returnable = 1),
            ApiError.StockLimitExceeded(onHand = 10, received = 5),
            ApiError.DeadLetterClosed,
            ApiError.DeadLetterChanged,
            ApiError.EarlierDeadLetterWaiting(Uuid.random()),
            ApiError.ReplayFailed("OrderRefused(error=OrderVersionConflict)"),
            ApiError.InvalidDismissal(listOf(FieldProblem.Required("reason"))),
            ApiError.InvalidQuery(listOf(FieldProblem.MaxLengthExceeded("q", expected = 200, actual = 201)))
        )

    private val fieldProblems: List<FieldProblem> = listOf(
        FieldProblem.Required("sku"),
        FieldProblem.MaxLengthExceeded("sku", expected = 32, actual = 40),
        FieldProblem.PatternMismatch("sku"),
        FieldProblem.Negative("price", actual = "-1.00"),
        FieldProblem.MaxDecimalPlacesExceeded("price", expected = 2, actual = 3),
        FieldProblem.MaxWholeDigitsExceeded("price", expected = 10, actual = 12),
        FieldProblem.MissingKey("translations", expected = "en"),
        FieldProblem.DuplicateKey("translations.en-US", actual = "en-US"),
        FieldProblem.NoLanguage("translations.und", actual = "und"),
        FieldProblem.MalformedLanguageTag("translations.e_s", tag = "e_s"),
        FieldProblem.InvalidUuid("lines.productId", actual = "not-a-uuid")
    )

    private val productChanges: List<ProductChange> = listOf(
        ProductChange.PriceChanged(from = twenty.toApi(), to = DomainMoney.usd(1500).unwrap().toApi()),
        ProductChange.NameChanged(from = "Lamp", to = "Desk Lamp"),
        ProductChange.DescriptionChanged(from = "A lamp", to = "A brighter lamp")
    )

    /** Mapped from domain events, so that every reason and error code is one the server really sends */
    private val events: List<Event> = cartEvents() + stockEvents() + checkoutEvents() + productEvents() +
        orderEvents() + paymentEvents() + attributeEvents() + productFamilyEvents() + showcaseEvents() + reservationEvents()

    private val actors: List<Actor> = listOf(
        Actor.Shopper(Uuid.random()),
        Actor.Admin("8d2e"),
        Actor.Visitor,
        Actor.Process("cart-expiry")
    )

    /**
     * Each event as it's sent, with each actor in turn, or none, with a correlation ID or none, and
     * through a subscription or not
     */
    private val recordedEvents: List<RecordedEvent> = events.mapIndexed { index, event ->
        RecordedEvent(
            event,
            correlationId = if (index % 3 == 0) null else Uuid.random(),
            actor = (actors + null)[index % (actors.size + 1)],
            via = if (index % 2 == 0) "inventory-from-sales" else null
        )
    }

    /** A record at each level, mapped as the routes map them, with and without what's optional */
    private val records: List<Record> = listOf(
        RecordView(
            id = "carts/0000000000@0000000000000000001",
            log = "carts",
            key = cartId.toString(),
            type = "CartItemAdded",
            level = "INFO",
            writtenAt = at,
            correlationId = Uuid.random(),
            actor = ServiceActor.Shopper(ShopperId.random()),
            via = null,
            details = """{"type":"CartItemAdded","level":"INFO","key":"$cartId","payload":{"quantity":1}}"""
        ),
        RecordView(
            id = "carts/0000000000@0000000000000000002",
            log = "operations",
            key = "cart",
            type = "CartRefused",
            level = "WARN",
            writtenAt = at,
            correlationId = null,
            actor = null,
            via = null,
            details = """{"type":"CartRefused","level":"WARN","key":"cart","payload":{}}"""
        ),
        RecordView(
            id = "carts/0000000000@0000000000000000003",
            log = "operations",
            key = "jobs",
            type = "PeriodicJobFailed",
            level = "ERROR",
            writtenAt = at,
            correlationId = Uuid.random(),
            actor = ServiceActor.Process("cart-expiry"),
            via = "cart-expiry",
            details = """{"type":"PeriodicJobFailed","level":"ERROR","key":"jobs","payload":{},"stackTrace":"..."}"""
        )
    ).map { it.toApi() }

    private fun cartEvents() =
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
            CartItemsMerged(cartId, sequenceNumber = 10, createdAt = at, from = CartId.random(), items = listOf(MergedItem(productId, productVersion = 1, quantity = 3))),
            CartMerged(cartId, sequenceNumber = 11, createdAt = at, into = CartId.random())
        ).map { it.toApi() }

    private fun stockEvents() =
        (
            listOf(
                StockReceived(productId, sequenceNumber = 1, createdAt = at, quantity = 5),
                StockRemoved(productId, sequenceNumber = 2, createdAt = at, quantity = 1),
                StockReserved(productId, sequenceNumber = 3, createdAt = at, quantity = 2, reservationId, expiresAt = at + 10.minutes),
                StockReturned(productId, sequenceNumber = 5, createdAt = at, quantity = 1, restockId),
                StockPinned(productId, sequenceNumber = 6, createdAt = at, quantity = 2, reservationId),
                StockUnpinned(productId, sequenceNumber = 7, createdAt = at, quantity = 2, reservationId),
                StockCommitted(productId, sequenceNumber = 8, createdAt = at, quantity = 1, reservationId)
            ) + ReleaseReason.entries.map { reason ->
                StockReleased(productId, sequenceNumber = 4, createdAt = at, quantity = 1, reservationId, reason)
            }
        ).map { it.toApi() }

    private fun checkoutEvents() =
        (
            listOf(
                checkoutStarted,
                CheckoutCompletionBegan(checkoutId, sequenceNumber = 1, createdAt = at),
                CheckoutCompletionAbandoned(checkoutId, sequenceNumber = 2, createdAt = at),
                CheckoutCompleted(checkoutId, sequenceNumber = 2, createdAt = at, reservationId)
            ) + EndReason.entries.map { reason ->
                CheckoutEnded(checkoutId, sequenceNumber = 2, createdAt = at, reason)
            }
        ).map { it.toApi() }

    private fun productEvents() =
        listOf(
            productCreated,
            ProductUpdated(
                productId,
                sequenceNumber = 1,
                createdAt = at,
                translations,
                attributes = ProductAttributes.NONE,
                price = twenty
            ),
            ProductPhotoAdded(productId, sequenceNumber = 2, createdAt = at, photoId),
            ProductPhotoRemoved(productId, sequenceNumber = 3, createdAt = at, photoId),
            ProductPhotosReordered(productId, sequenceNumber = 4, createdAt = at, listOf(PhotoId.random(), photoId)),
            productJoinedFamily
        ).map { it.toApi() }

    private fun orderEvents() =
        listOf(
            orderPlaced,
            ReturnStarted(orderId, sequenceNumber = 1, createdAt = at, returnId, returnLines),
            ReturnRestocked(orderId, sequenceNumber = 2, createdAt = at, returnId, captureId = "cap_1", amount = twenty),
            ReturnRefunded(orderId, sequenceNumber = 3, createdAt = at, returnId, refundId = "re_1", returnLines),
            ReturnRefundFailed(orderId, sequenceNumber = 3, createdAt = at, returnId)
        ).map { it.toApi() }

    private fun paymentEvents(): List<Event> {
        val errors: List<PaymentError> = DeclineReason.entries.map(::PaymentDeclined) + listOf(
            InvalidPaymentMethod("tok_bad"),
            PaymentUnavailable,
            AuthorizationNotFound("auth_1"),
            AuthorizationClosed("auth_1"),
            CaptureNotFound("cap_1"),
            RefundExceedsCapture("cap_1", refundable = twenty, requested = DomainMoney.usd(2500).unwrap()),
            RefundRefused("cap_1")
        )
        assertEquals(PaymentError::class.sealedSubclasses.toSet(), errors.map { it::class }.toSet())
        // The reference and authorization are only known for some failures
        val failed = errors.map { error ->
            PaymentFailed(sequenceNumber = 5, createdAt = at, reference = null, idempotencyKey = "key_5", authorizationId = null, error = error)
        }
        return (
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
        ).map { it.toApi() }
    }

    private fun attributeEvents() =
        listOf(
            AttributeCreated(attributeId, createdAt = at, names),
            AttributeRenamed(attributeId, sequenceNumber = 1, createdAt = at, names)
        ).map { it.toApi() }

    private fun productFamilyEvents() =
        listOf(
            familyCreated,
            familyProductAdded,
            ProductFamilyTextUpdated(familyId, sequenceNumber = 2, createdAt = at, translations),
            ProductFamilyProductRemoved(familyId, sequenceNumber = 3, createdAt = at, productId),
            ProductFamilyValuesChanged(familyId, sequenceNumber = 4, createdAt = at, productId, variantValues),
            ProductFamilyAttributesChanged(
                familyId,
                sequenceNumber = 5,
                createdAt = at,
                listOf(attributeId),
                listOf(FamilyProduct(productId, variantValues))
            )
        ).map { it.toApi() }

    private fun showcaseEvents() =
        listOf(
            ShowcaseCreated(showcaseId, createdAt = at, ShowcaseName.HOME, listOf(productId)),
            ShowcaseProductAdded(showcaseId, sequenceNumber = 1, createdAt = at, productId),
            ShowcaseProductRemoved(showcaseId, sequenceNumber = 2, createdAt = at, productId),
            ShowcaseProductsReordered(showcaseId, sequenceNumber = 3, createdAt = at, listOf(ProductId.random(), productId))
        ).map { it.toApi() }

    private fun reservationEvents() =
        (
            listOf(
                ReservationRequested(reservationId, createdAt = at, holder = "cart-1", reservationLines, expiresAt = at + 10.minutes),
                ReservationHeld(reservationId, sequenceNumber = 1, createdAt = at),
                ReservationPinned(reservationId, sequenceNumber = 2, createdAt = at),
                ReservationUnpinned(reservationId, sequenceNumber = 3, createdAt = at),
                ReservationCommitted(reservationId, sequenceNumber = 4, createdAt = at)
            ) + ReleaseReason.entries.map { reason ->
                ReservationReleased(reservationId, sequenceNumber = 4, createdAt = at, reason)
            }
        ).map { it.toApi() }

    /** Rebuilt from events, as the service rebuilds them, with every status each kind can have */
    private fun entityVersions(): List<EntityVersion> {
        val product = Product.applyCreate(productCreated)
        val attribute = Attribute.applyCreate(AttributeCreated(attributeId, createdAt = at, names))
        val family = ProductFamily.applyCreate(familyCreated)
        val showcase = Showcase.applyCreate(ShowcaseCreated(showcaseId, createdAt = at, ShowcaseName.HOME, emptyList()))
            .let { created -> created.applyEvent(ShowcaseProductAdded(showcaseId, sequenceNumber = 1, createdAt = at, productId)) }
        val cartCreated = CartCreated(cartId, ShopperId.random(), at)
        val cart = Cart.applyCreate(cartCreated)
            .applyEvent(CartItemAdded(cartId, sequenceNumber = 1, createdAt = at, productId, productVersion = 2, quantity = 3))
            .applyEvent(CartCheckoutStarted(cartId, sequenceNumber = 2, createdAt = at, checkoutId))
        val checkout = Checkout.applyStarted(checkoutStarted)
        val checkouts = listOf(
            checkout,
            checkout.applyEvent(CheckoutCompletionBegan(checkoutId, sequenceNumber = 1, createdAt = at)),
            checkout.applyEvent(CheckoutCompletionBegan(checkoutId, sequenceNumber = 1, createdAt = at))
                .applyEvent(CheckoutCompleted(checkoutId, sequenceNumber = 2, createdAt = at, reservationId))
        ) + EndReason.entries.map { reason ->
            checkout.applyEvent(CheckoutEnded(checkoutId, sequenceNumber = 1, createdAt = at, reason))
        }
        val order = Order.applyPlaced(orderPlaced)
            .applyEvent(ReturnStarted(orderId, sequenceNumber = 1, createdAt = at, returnId, returnLines))
        val reservation = Reservation.applyRequested(
            ReservationRequested(reservationId, createdAt = at, holder = "cart-1", reservationLines, expiresAt = at + 10.minutes)
        )
        val held = reservation.applyEvent(ReservationHeld(reservationId, sequenceNumber = 1, createdAt = at))
        val pinned = held.applyEvent(ReservationPinned(reservationId, sequenceNumber = 2, createdAt = at))
        val reservations = listOf(
            reservation,
            held,
            pinned,
            pinned.applyEvent(ReservationCommitted(reservationId, sequenceNumber = 3, createdAt = at))
        ) + ReleaseReason.entries.map { reason ->
            reservation.applyEvent(ReservationReleased(reservationId, sequenceNumber = 1, createdAt = at, reason))
        }
        return (
            listOf(
                EntityVersionView.Product(product),
                EntityVersionView.Product(product.applyEvent(productJoinedFamily)),
                EntityVersionView.Attribute(attribute),
                EntityVersionView.ProductFamily(family),
                EntityVersionView.ProductFamily(family.applyEvent(familyProductAdded)),
                EntityVersionView.Showcase(showcase),
                EntityVersionView.Cart(Cart.applyCreate(cartCreated)),
                EntityVersionView.Cart(cart),
                EntityVersionView.Order(order)
            ) + checkouts.map(EntityVersionView::Checkout) + reservations.map(EntityVersionView::Reservation)
        ).map { it.toApi(emptyList()) }
    }

    /** Fails naming the cases of [family] that [examples] leaves out */
    private fun <T : Any> assertCoversEveryCase(family: KClass<T>, examples: List<T>) {
        assertEquals(emptySet(), family.sealedSubclasses.toSet() - examples.map { it::class }.toSet())
    }

    @Test
    fun `there is an example of every wire type the frontend mirrors`() {
        assertCoversEveryCase(ApiError::class, apiErrors)
        assertCoversEveryCase(FieldProblem::class, fieldProblems)
        assertCoversEveryCase(ProductChange::class, productChanges)
        assertCoversEveryCase(Event::class, events)
        assertCoversEveryCase(Actor::class, actors)
        assertCoversEveryCase(EntityVersion::class, entityVersions())
    }

    @Test
    fun `writes the examples for the frontend to type check`() {
        val file = Path.of(checkNotNull(System.getProperty(EXAMPLES)) { "Gradle sets $EXAMPLES to where the examples go" })
        val frontend = Path.of(checkNotNull(System.getProperty(FRONTEND)) { "Gradle sets $FRONTEND to the frontend's sources" })
        val sources = file.parent.relativize(frontend).invariantSeparatorsPathString

        val header = """
            // Written by FrontendMirrorTest. Each example is what the server writes, and type checking
            // this file fails if the frontend's copy of its type doesn't match.
            import type { ApiError, ServerFieldProblem } from "$sources/types";
            import type { Actor, EntityVersion, LogEvent, TopicRecord } from "$sources/events/types";
            import type { ProductChange } from "$sources/catalog/published/types";

            // Fails, naming the case, when the frontend has one that the server never sends
            type Covers<Missing extends never> = Missing;

            // The client adds the id, from the SSE event's id
            type Sent<T> = T extends unknown ? Omit<T, "id"> : never;
            """.trimIndent()

        file.createParentDirectories().writeText(
            listOf(
                header,
                examples("apiErrors", "ApiError", "code", apiErrors.map { it to it.code }),
                examples("fieldProblems", "ServerFieldProblem", "error", fieldProblems.map { it to it.error }),
                examples("productChanges", "ProductChange", "type", productChanges.map { it to it.type }),
                examples("events", "Sent<LogEvent>", "type", recordedEvents.map { it to it.event.type }, union = "LogEvent"),
                examples("actors", "Actor", "kind", actors.map { it to it.kind }),
                examples("records", "TopicRecord", "level", records.map { it to it.level }),
                examples("entityVersions", "EntityVersion", "type", entityVersions().map { it to it.type })
            ).joinToString(separator = "\n\n", postfix = "\n")
        )
    }

    /**
     * An array of [examples], each with its value of [discriminator], typed as [type], and a check
     * that [union] has no case they leave out
     */
    private fun examples(
        name: String,
        type: String,
        discriminator: String,
        examples: List<Pair<Any, String>>,
        union: String = type
    ): String {
        val json = commerceObjectMapper.writerWithDefaultPrettyPrinter()
            .writeValueAsString(examples.map { (example, _) -> example })
        val cases = examples.map { (_, case) -> case }.distinct().joinToString(" | ") { case -> "\"$case\"" }
        val typeName = name.replaceFirstChar { it.uppercase() }
        return "export const $name: $type[] = $json;\n\n" +
            "export type ${typeName}Covered = Covers<Exclude<$union[\"$discriminator\"], $cases>>;"
    }

    companion object {
        const val EXAMPLES = "commerce.frontendMirror.examples"
        const val FRONTEND = "commerce.frontendMirror.frontend"
    }
}
