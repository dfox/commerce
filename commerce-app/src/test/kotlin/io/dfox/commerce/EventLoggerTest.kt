package io.dfox.commerce

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.inventory.InventoryEventCodec
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.domain.sales.checkout.CheckoutClosed
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.service.backoffice.AdminServiceError.ProductRefused
import io.dfox.commerce.domain.sales.cart.CartNotFound as DomainCartNotFound
import io.dfox.commerce.domain.catalog.product.toInput
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.unwrap
import ch.qos.logback.classic.Level
import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.fasterxml.jackson.databind.JsonNode
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.product.ProductUpdated
import io.dfox.commerce.domain.inventory.StockReceived
import io.dfox.commerce.http.commerceObjectMapper
import io.dfox.commerce.service.sales.cart.CartServiceError.CartRefused
import io.dfox.commerce.service.backoffice.AdminServiceError.InvalidProduct
import io.dfox.commerce.service.sales.cart.CartSnapshotsUpdated
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutExpiryFailed
import io.dfox.commerce.validation.Required
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.MissingKey
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.slf4j.LoggerFactory
import java.util.Locale
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.time.Instant

class EventLoggerTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun logged(vararg messages: Any): List<ILoggingEvent> = runBlocking {
        val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            launchEventLogger(flowOf(*messages)).join()
            appender.list.toList()
        } finally {
            logger.detachAppender(appender)
        }
    }

    private fun ILoggingEvent.json(): JsonNode = commerceObjectMapper.readTree(formattedMessage)

    @Test
    fun testLogsEventsAsInfoInJsonWithTheirType() {
        val productId = ProductId.random()

        val logged = logged(
            StockReceived(
                productId,
                sequenceNumber = 1,
                createdAt = at,
                quantity = 3
            )
        ).single()

        assertEquals(Level.INFO, logged.level)
        val json = logged.json()
        assertEquals("StockReceived", json["type"].asText())
        assertEquals(productId.toString(), json["productId"].asText())
        assertEquals(1, json["sequenceNumber"].asInt())
        assertEquals("2026-01-01T12:00:00Z", json["createdAt"].asText())
        assertEquals(3, json["quantity"].asInt())
    }

    @Test
    fun testLogsASkuAsItsText() {
        val created = Product.create(
            id = ProductId.random(),
            sku = "KIT-1001",
            texts = ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(),
            price = cents(100),
            createdAt = at
        ).unwrap()

        assertEquals("KIT-1001", logged(created).single().json()["sku"].asText())
    }

    @Test
    fun testTypeComesFirst() {
        val logged = logged(CartSnapshotsUpdated(at, 2)).single()

        assertEquals("type", logged.json().fieldNames().next())
    }

    @Test
    fun testLogsMoneyInJson() {
        val logged = logged(
            ProductUpdated(
                productId = ProductId.random(),
                sequenceNumber = 1,
                createdAt = at,
                translations = ProductTranslations.default("Lamp", "A description").unwrap(),
                price = Money.usd(2500).unwrap()
            )
        ).single()

        val price = logged.json()["price"]
        assertEquals(0, BigDecimal("25.00").compareTo(price["amount"].decimalValue()))
        assertEquals("USD", price["currency"].asText())
    }

    @Test
    fun testLogsTranslationsByLanguage() {
        val translations = ProductTranslations.of(
            mapOf(ProductTranslations.DEFAULT_LOCALE to ProductText.of("Lamp", "A description").unwrap(), Locale.forLanguageTag("es") to ProductText.of("Lámpara", "A description").unwrap())
        ).unwrap()

        val logged = logged(
            ProductUpdated(
                productId = ProductId.random(),
                sequenceNumber = 1,
                createdAt = at,
                translations,
                price = Money.usd(1).unwrap()
            )
        ).single()

        assertEquals("Lámpara", logged.json()["translations"]["byLocale"]["es"]["name"].asText())
    }

    @Test
    fun testLogsALocaleAsItsTag() {
        val translations = ProductTranslations.of(
            mapOf(ProductTranslations.DEFAULT_LOCALE to ProductText.of("Lamp", "A description").unwrap(), Locale.forLanguageTag("es-MX") to ProductText.of("Lamparita", "A description").unwrap())
        ).unwrap()

        val logged = logged(
            ProductUpdated(
                productId = ProductId.random(),
                sequenceNumber = 1,
                createdAt = at,
                translations,
                price = Money.usd(1).unwrap()
            )
        ).single()

        assertEquals("Lamparita", logged.json()["translations"]["byLocale"]["es-MX"]["name"].asText())
    }

    @Test
    fun testLogsServiceErrorsAsWarnings() {
        val cartId = CartId.random()

        val logged = logged(CartRefused(DomainCartNotFound(cartId))).single()

        assertEquals(Level.WARN, logged.level)
        assertEquals("CartRefused", logged.json()["type"].asText())
        assertEquals("CartNotFound", logged.json()["error"]["type"].asText())
        assertEquals(cartId.toString(), logged.json()["error"]["cartId"].asText())
        assertNull(logged.throwableProxy)
    }

    @Test
    fun testLogsWhichValidationErrorsAProductHad() {
        val logged = logged(
            InvalidProduct(
                listOf(
                    FieldInvalid("translations", FieldInvalid("es", FieldInvalid("name", Required))),
                    FieldInvalid("translations", MissingKey(Locale.forLanguageTag("es-MX")))
                )
            )
        ).single()

        val errors = logged.json()["errors"]
        assertEquals(Level.WARN, logged.level)
        assertEquals("FieldInvalid", errors[0]["type"].asText())
        assertEquals("Required", errors[0]["error"]["error"]["error"]["type"].asText())
        assertEquals("MissingKey", errors[1]["error"]["type"].asText())
        assertEquals("es-MX", errors[1]["error"]["expected"].asText())
    }

    @Test
    fun testLogsAPaymentFailureAsAWarningSayingWhichError() {
        val logged = logged(
            PaymentFailed(
                sequenceNumber = 1,
                createdAt = at,
                reference = "checkout-1",
                authorizationId = null,
                error = PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)
            )
        ).single()

        assertEquals(Level.WARN, logged.level)
        assertEquals("PaymentFailed", logged.json()["type"].asText())
        assertEquals("PaymentDeclined", logged.json()["error"]["type"].asText())
        assertEquals("INSUFFICIENT_FUNDS", logged.json()["error"]["reason"].asText())
    }

    @Test
    fun testLogsAnErrorWithNoFieldsByItsType() {
        val logged = logged(
            PaymentFailed(
                sequenceNumber = 1,
                createdAt = at,
                reference = "checkout-1",
                authorizationId = null,
                error = PaymentUnavailable
            )
        ).single()

        assertEquals("PaymentUnavailable", logged.json()["error"]["type"].asText())
    }

    @Test
    fun testLogsWhichDomainErrorAServicePassedOn() {
        val productId = ProductId.random()

        val logged = logged(ProductRefused(ProductVersionConflict(productId, 2, 2))).single()

        assertEquals("ProductRefused", logged.json()["type"].asText())
        assertEquals("ProductVersionConflict", logged.json()["error"]["type"].asText())
        assertEquals(productId.toString(), logged.json()["error"]["productId"].asText())
    }

    @Test
    fun testLogsCheckoutStatusesThatHaveNoFields() {
        val logged = logged(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Completed)),
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED)))
        )

        assertEquals("CheckoutClosed", logged[0].json()["error"]["type"].asText())
        assertEquals("Completed", logged[0].json()["error"]["status"].asText())
        assertEquals("Ended(reason=EXPIRED)", logged[1].json()["error"]["status"].asText())
    }

    @Test
    fun testLogsBackgroundFailuresAsErrorsWithTheStackTraceOutsideTheJson() {
        val logged = logged(CheckoutExpiryFailed(at, IllegalStateException("Sweep failed"))).single()

        assertEquals(Level.ERROR, logged.level)
        assertEquals("Sweep failed", logged.throwableProxy.message)
        val json = logged.json()
        assertEquals("CheckoutExpiryFailed", json["type"].asText())
        assertEquals("java.lang.IllegalStateException: Sweep failed", json["cause"].asText())
        assertFalse(logged.formattedMessage.contains("stackTrace"))
    }

    @Test
    fun testFailureThatIsAlsoAServiceErrorIsStillLoggedAsAnError() {
        val error: ServiceError = CheckoutExpiryFailed(at, IllegalStateException("Sweep failed"))

        assertEquals(Level.ERROR, logged(error).single().level)
    }

    @Test
    fun testLogsSomethingThatIsNotAnObject() {
        assertEquals("\"Hello\"", logged("Hello").single().formattedMessage)
    }

    @Test
    fun testMessageThatCannotBeConvertedIsLoggedAsTextAndLoggingContinues() {
        class Unconvertible {
            val value: String get() = throw IllegalStateException("No value")
            override fun toString() = "Unconvertible"
        }

        val logged = logged(Unconvertible(), CartSnapshotsUpdated(at, 1))

        assertEquals("Unconvertible", logged[0].formattedMessage)
        assertEquals("CartSnapshotsUpdated", logged[1].json()["type"].asText())
    }

    @Test
    fun testLogsMessagesInOrder() {
        val logged = logged(CartSnapshotsUpdated(at, 1), CartSnapshotsUpdated(at, 2))

        assertEquals(listOf(1, 2), logged.map { it.json()["updated"].asInt() })
    }

    @Test
    fun testLogsARecordAsItsEnvelopeWithWhereItIsInItsLog() {
        val restockId = RestockId.random()
        val event = StockRestocked(restockId)
        val record = LogRecord(
            log = "inventory",
            position = PartitionOffset(partition = 1, offset = 7),
            key = event.key,
            value = InventoryEventCodec.encode(event)
        )

        val json = logged(record).single().json()

        assertEquals("StockRestocked", json["type"].asText())
        assertEquals("inventory", json["log"].asText())
        assertEquals("p1@7", json["position"].asText())
        assertEquals(restockId.toString(), json["payload"]["restockId"].asText())
    }
}
