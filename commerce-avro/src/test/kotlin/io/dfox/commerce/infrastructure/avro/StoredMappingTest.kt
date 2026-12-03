package io.dfox.commerce.infrastructure.avro

import io.dfox.commerce.domain.catalog.published.PhotoId
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNames
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductAttributes
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.inventory.Hold
import io.dfox.commerce.domain.inventory.InventoryItem
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import io.dfox.commerce.domain.operations.deadletter.DismissalReason
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationStatus
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderReturn
import io.dfox.commerce.domain.sales.order.ReturnLine
import io.dfox.commerce.domain.sales.order.ReturnStatus
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.service.reporting.ProductSalesLine
import java.util.Locale
import io.dfox.commerce.avro.stored.Reservation as AvroReservation
import io.dfox.commerce.avro.stored.Checkout as AvroCheckout
import io.dfox.commerce.avro.stored.Order as AvroOrder
import io.dfox.commerce.avro.stored.DeadLetter as AvroDeadLetter
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import kotlin.test.assertFailsWith
import io.dfox.commerce.avro.stored.OrderReturn as AvroOrderReturn
import io.dfox.commerce.avro.reservations.ReservationLine as AvroReservationLine
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.avro.Money as AvroMoney
import io.dfox.commerce.avro.stored.ProductSalesLine as AvroProductSalesLine

class StoredMappingTest {

    // Nanoseconds, which a time must keep to be read back equal
    private val at = Instant.parse("2026-01-01T12:00:00.123456789Z")
    private val productId = ProductId.random()
    private val otherProductId = ProductId.random()
    private val cartId = CartId.random()
    private val otherCartId = CartId.random()
    private val checkoutId = CheckoutId.random()
    private val reservationId = ReservationId.random()
    private val twenty = Money.usd(2000).unwrap()
    private val translations = ProductTranslations.of(
        mapOf(
            ProductTranslations.DEFAULT_LOCALE to ProductText.of("Lamp", "A lamp").unwrap(),
            Locale.forLanguageTag("es-MX") to ProductText.of("Lámpara", "Una lámpara").unwrap()
        )
    ).unwrap()

    /** Writes [value] as a store keeps it and reads it back */
    private fun <V : Any> StoredMapping<V>.read(value: V): V = decode(encode(value)).unwrap()

    private fun checkout(status: CheckoutStatus, completionBeganAt: Instant?) =
        Checkout.restore(
            id = checkoutId,
            version = 3,
            cartId = cartId,
            cartVersion = 4,
            reservationId = reservationId,
            lines = listOf(CheckoutLine(productId, quantity = 2, unitPrice = twenty)),
            expiresAt = at + 15.minutes,
            status = status,
            completionBeganAt = completionBeganAt
        )

    private fun reservation(status: ReservationStatus) =
        Reservation.restore(
            id = reservationId,
            version = 2,
            holder = cartId.toString(),
            lines = listOf(ReservationLine(productId, 2), ReservationLine(otherProductId, 1)),
            expiresAt = at + 15.minutes,
            status = status,
            requestedAt = at
        )

    @Test
    fun `a product is read back with every translation attribute and photo in order`() {
        val attributes = ProductAttributes.parse(
            mapOf(AttributeId.random() to listOf("Blue", "Red"), AttributeId.random() to listOf("Cotton"))
        ).unwrap()
        val product = Product.restore(
            productId,
            version = 2,
            sku("KIT-1001"),
            translations,
            attributes,
            twenty,
            photos = listOf(PhotoId.random(), PhotoId.random()),
            familyId = ProductFamilyId.random()
        )

        assertEquals(product, StoredProductAvro.read(product))
    }

    @Test
    fun `an attribute is read back with every name`() {
        val names = AttributeNames.parse(mapOf("en" to "Color", "es" to "Color")).unwrap()
        val attribute = Attribute.restore(
            AttributeId.random(),
            version = 1,
            createdAt = at,
            names
        )

        assertEquals(attribute, StoredAttributeAvro.read(attribute))
    }

    @Test
    fun `a product that is in no family is read back`() {
        val product = newProduct(productId)

        assertEquals(product, StoredProductAvro.read(product))
    }

    @Test
    fun `a product family is read back with its products in order`() {
        val color = AttributeId.random()
        fun values(value: String) = VariantValues.parse(mapOf(color to value)).unwrap()
        val family = ProductFamily.restore(
            ProductFamilyId.random(),
            version = 2,
            createdAt = at,
            translations,
            attributes = listOf(color),
            products = listOf(FamilyProduct(otherProductId, values("Red")), FamilyProduct(productId, values("Black")))
        )

        assertEquals(family, StoredProductFamilyAvro.read(family))
    }

    @Test
    fun `a showcase is read back with its products in order`() {
        val showcase = Showcase.restore(
            ShowcaseId.random(),
            version = 2,
            createdAt = at,
            ShowcaseName.HOME,
            products = listOf(otherProductId, productId)
        )

        assertEquals(showcase, StoredShowcaseAvro.read(showcase))
    }

    @Test
    fun `a cart is read back with its owner, its items, when it last changed, the checkout holding it and the carts merged into it`() {
        val items = listOf(
            Cart.StoredItem(productId, productVersion = 1, quantity = 2, updatedAt = at),
            Cart.StoredItem(otherProductId, productVersion = 3, quantity = 1, updatedAt = at + 1.minutes)
        )
        listOf(null, checkoutId).forEach { holder ->
            val cart = StoredCartAvro.read(
                Cart.restore(
                    cartId,
                    owner,
                    version = 5,
                    items,
                    updatedAt = at + 2.minutes,
                    checkoutId = holder,
                    mergedFrom = setOf(otherCartId)
                )
            )

            assertEquals(cartId, cart.id)
            assertEquals(owner, cart.owner)
            assertEquals(5, cart.version)
            assertEquals(at + 2.minutes, cart.updatedAt)
            assertEquals(holder, cart.checkoutId)
            assertEquals(setOf(otherCartId), cart.mergedFrom)
            assertEquals(
                items,
                cart.items.map { Cart.StoredItem(it.productId, it.productVersion, it.quantity, it.updatedAt) }
            )
        }
    }

    @Test
    fun `a shopper is read back with their cart and the carts waiting to be merged into it`() {
        val shopper = StoredShopperAvro.read(Shopper.restore(owner, version = 2, cartId, updatedAt = at, signedIn = true, waiting = listOf(otherCartId)))

        assertEquals(owner, shopper.id)
        assertEquals(2, shopper.version)
        assertEquals(cartId, shopper.cartId)
        assertEquals(at, shopper.updatedAt)
        assertEquals(listOf(otherCartId), shopper.waiting)
    }

    private val owner = ShopperId.random()

    private val dismissed = DeadLetterStatus.Dismissed(DismissalReason.of("Refunded by hand").unwrap(), at)

    private fun deadLetter(status: DeadLetterStatus) =
        DeadLetter.restore(
            id = DeadLetterId.random(),
            version = 2,
            subscription = "sales-from-payments",
            source = "payments",
            position = "0@7",
            key = "ret_1",
            eventType = null,
            reason = "Can't be read: unknown type",
            attempts = 10,
            failedReplays = 1,
            deadLetteredAt = at,
            status = status
        )

    private fun orderWithReturn(status: ReturnStatus) =
        Order.restore(
            id = OrderId(checkoutId.value),
            version = 4,
            cartId = cartId,
            placedAt = at,
            lines = listOf(OrderLine(productId, sku("KIT-1001"), translations, quantity = 4, unitPrice = twenty, photo = null)),
            captureId = "cap_1",
            returns = listOf(OrderReturn(ReturnId.random(), listOf(ReturnLine(productId, quantity = 1, unitPrice = twenty)), startedAt = at, status))
        )

    @Test
    fun `a dead letter is read back at every status`() {
        val statuses = listOf(
            DeadLetterStatus.Waiting,
            DeadLetterStatus.Replayed(at),
            DeadLetterStatus.Dismissed(DismissalReason.of("Refunded by hand").unwrap(), at)
        )
        val deadLetters = statuses.map { status ->
            DeadLetter.restore(
                id = DeadLetterId.random(),
                version = 2,
                subscription = "sales-from-payments",
                source = "payments",
                position = "0@7",
                key = "ret_1",
                eventType = null,
                reason = "Can't be read: unknown type",
                attempts = 10,
                failedReplays = 1,
                deadLetteredAt = at,
                status = status
            )
        }

        deadLetters.forEach { deadLetter -> assertEquals(deadLetter, StoredDeadLetterAvro.read(deadLetter)) }
    }

    @Test
    fun `a checkout is read back at every status`() {
        val checkouts = listOf(
            checkout(CheckoutStatus.Active, completionBeganAt = null),
            checkout(CheckoutStatus.Completing, completionBeganAt = at),
            checkout(CheckoutStatus.Completed, completionBeganAt = at)
        ) + EndReason.entries.map { reason -> checkout(CheckoutStatus.Ended(reason), completionBeganAt = null) }

        checkouts.forEach { checkout -> assertEquals(checkout, StoredCheckoutAvro.read(checkout)) }
    }

    @Test
    fun `an order is read back with its returns at every status`() {
        val returnLines = listOf(ReturnLine(productId, quantity = 1, unitPrice = twenty))
        val statuses = listOf(
            ReturnStatus.Started,
            ReturnStatus.Restocked,
            ReturnStatus.Refunded("re_1"),
            ReturnStatus.RefundFailed
        )
        val order = Order.restore(
            id = OrderId(checkoutId.value),
            version = 4,
            cartId = cartId,
            placedAt = at,
            lines = listOf(OrderLine(productId, sku("KIT-1001"), translations, quantity = 4, unitPrice = twenty, photo = PhotoId.random())),
            captureId = "cap_1",
            returns = statuses.mapIndexed { index, status ->
                OrderReturn(ReturnId.random(), returnLines, startedAt = at + index.minutes, status)
            }
        )

        assertEquals(order, StoredOrderAvro.read(order))
    }

    @Test
    fun `an inventory item is read back with its holds`() {
        val item = InventoryItem.restore(
            productId,
            version = 6,
            onHand = 10,
            holds = mapOf(
                reservationId to Hold(2, at + 15.minutes),
                ReservationId.random() to Hold(1, at, pinned = true)
            ),
            updatedAt = at
        )

        assertEquals(item, StoredInventoryItemAvro.read(item))
    }

    @Test
    fun `a reservation is read back at every status`() {
        val statuses = listOf(
            ReservationStatus.Holding,
            ReservationStatus.Active,
            ReservationStatus.Pinned,
            ReservationStatus.Committed
        ) + ReleaseReason.entries.map { ReservationStatus.Released(it) }

        statuses.forEach { status -> assertEquals(reservation(status), StoredReservationAvro.read(reservation(status))) }
    }

    @Test
    fun `a product's sales are read back`() {
        val line = ProductSalesLine(unitsSold = 3, revenue = twenty)

        assertEquals(line, StoredProductSalesLineAvro.read(line))
    }

    @Test
    fun `an amount is read back`() {
        assertEquals(twenty, StoredMoneyAvro.read(twenty))
    }

    @Test
    fun `a value the domain refuses can't be read`() {
        val record = AvroProductSalesLine.newBuilder()
            .setUnitsSold(1)
            .setRevenue(AvroMoney.newBuilder().setAmount("1.234").setCurrency("USD").build())
            .build()

        val error = assertNotNull(StoredProductSalesLineAvro.decode(AvroCodec.encodeValue(record)).getError())

        assertEquals(true, error.reason.startsWith("Invalid money 1.234 USD"), error.reason)
    }

    @Test
    fun `a value of another kind can't be read`() {
        val bytes = StoredProductSalesLineAvro.encode(ProductSalesLine(unitsSold = 1, revenue = twenty))

        val error = assertNotNull(StoredCartAvro.decode(bytes).getError())

        assertEquals("Unknown event io.dfox.commerce.avro.stored.ProductSalesLine", error.reason)
    }

    @Test
    fun `an inventory item that never changed is read back`() {
        val item = InventoryItem.create(productId)

        assertEquals(item, StoredInventoryItemAvro.read(item))
    }

    @Test
    fun `a stored reservation with a line that holds nothing can't be read`() {
        val stored = StoredReservationAvro.toAvro(reservation(ReservationStatus.Active)) as AvroReservation
        val empty = AvroReservationLine.newBuilder(stored.lines[0]).setQuantity(0).build()
        val record = AvroReservation.newBuilder(stored).setLines(listOf(empty)).build()

        assertEquals(EventDecodeFailed("A reservation line can't hold 0"), StoredReservationAvro.fromAvro(record).getError())
    }

    @Test
    fun `a stored dead letter with a reason the domain refuses can't be read`() {
        val stored = StoredDeadLetterAvro.toAvro(deadLetter(dismissed)) as AvroDeadLetter
        val record = AvroDeadLetter.newBuilder(stored).setDismissalReason(" ").build()

        val error = assertNotNull(StoredDeadLetterAvro.fromAvro(record).getError())

        assertEquals(true, error.reason.startsWith("Invalid dismissal reason"), error.reason)
    }

    @Test
    fun `a stored status without what it needs is a bug`() {
        val reservation = AvroReservation.newBuilder(
            StoredReservationAvro.toAvro(reservation(ReservationStatus.Released(ReleaseReason.EXPIRED))) as AvroReservation
        ).setReleaseReason(null).build()
        val checkout = AvroCheckout.newBuilder(
            StoredCheckoutAvro.toAvro(checkout(CheckoutStatus.Ended(EndReason.EXPIRED), completionBeganAt = null)) as AvroCheckout
        ).setEndReason(null).build()
        val refunded = StoredOrderAvro.toAvro(orderWithReturn(ReturnStatus.Refunded("re_1"))) as AvroOrder
        val order = AvroOrder.newBuilder(refunded)
            .setReturns(listOf(AvroOrderReturn.newBuilder(refunded.returns[0]).setRefundId(null).build()))
            .build()
        val dismissed = AvroDeadLetter.newBuilder(StoredDeadLetterAvro.toAvro(deadLetter(dismissed)) as AvroDeadLetter)
            .setDismissalReason(null)
            .build()
        val replayed = AvroDeadLetter.newBuilder(StoredDeadLetterAvro.toAvro(deadLetter(DeadLetterStatus.Replayed(at))) as AvroDeadLetter)
            .setClosedAt(null)
            .build()

        val _ = assertFailsWith<IllegalStateException> { StoredReservationAvro.fromAvro(reservation) }
        val _ = assertFailsWith<IllegalStateException> { StoredCheckoutAvro.fromAvro(checkout) }
        val _ = assertFailsWith<IllegalStateException> { StoredOrderAvro.fromAvro(order) }
        val _ = assertFailsWith<IllegalStateException> { StoredDeadLetterAvro.fromAvro(dismissed) }
        val _ = assertFailsWith<IllegalStateException> { StoredDeadLetterAvro.fromAvro(replayed) }
    }

    @Test
    fun `every stored kind refuses a record of another kind`() {
        val sales = StoredProductSalesLineAvro.toAvro(ProductSalesLine(unitsSold = 1, revenue = twenty))
        val mappings = listOf(
            StoredAttributeAvro,
            StoredCartAvro,
            StoredCheckoutAvro,
            StoredDeadLetterAvro,
            StoredInventoryItemAvro,
            StoredMoneyAvro,
            StoredOrderAvro,
            StoredProductAvro,
            StoredProductFamilyAvro,
            StoredReservationAvro,
            StoredShowcaseAvro
        )

        mappings.forEach { mapping ->
            assertEquals(EventDecodeFailed("Unknown event io.dfox.commerce.avro.stored.ProductSalesLine"), mapping.fromAvro(sales).getError())
        }
        assertEquals(
            EventDecodeFailed("Unknown event io.dfox.commerce.avro.Money"),
            StoredProductSalesLineAvro.fromAvro(StoredMoneyAvro.toAvro(twenty)).getError()
        )
    }
}
