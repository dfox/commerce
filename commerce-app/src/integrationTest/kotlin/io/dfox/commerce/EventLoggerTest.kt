package io.dfox.commerce

import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.messaging.topics
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.EventDeadLettered
import io.dfox.commerce.infrastructure.messaging.JsonMessages
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.UnreadableRecordLog
import io.dfox.commerce.domain.sales.checkout.CheckoutClosed
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.service.backoffice.AdminServiceError.ProductRefused
import io.dfox.commerce.domain.sales.cart.CartNotFound as DomainCartNotFound
import io.dfox.commerce.domain.catalog.product.toInput
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductAttributes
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
import io.dfox.commerce.service.sales.cart.CartsExpired
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutExpiryFailed
import io.dfox.commerce.validation.Required
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.MissingKey
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.flow.toList
import org.slf4j.LoggerFactory
import java.util.Locale
import java.math.BigDecimal
import org.junit.jupiter.api.parallel.Isolated
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// Run alone, since while another class's first logger is still being set up, SLF4J hands out stand-ins, which this can't add an appender to
@Isolated
class EventLoggerTest {

    // One partition, so a topic's records are logged in the order they were published, the first at p0@0
    private val servers = TestServers(partitions = 1)

    @AfterTest
    fun closeServers() = servers.close()

    private val topics = servers.topics()

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    /** Logs [messages] as the application puts them on its topics: a service's as an operation, and an event on its family's */
    private fun logged(vararg messages: Any): List<ILoggingEvent> {
        val logs = mutableSetOf<EventLog<*>>()
        return loggedFrom(logs, count = messages.size) {
            messages.forEach { message -> logs.add(publish(message)) }
        }
    }

    /** Puts [message] on the topic the application would, and returns it */
    private suspend fun publish(message: Any): EventLog<*> =
        when (message) {
            is ServiceEvent, is ServiceError -> topics.operations.also { it.publish(JsonMessages.operation(message, source = "test")) }
            is ProductEvent -> topics.products.also { it.publish(message) }
            is InventoryEvent -> topics.stock.also { it.publish(message) }
            is PaymentEvent -> topics.paymentWebhooks.also { it.publish(message) }
            else -> throw IllegalArgumentException("No topic for $message")
        }

    /** What the logger logs from [logs], once [publish] has put [count] records in them */
    private fun loggedFrom(logs: Collection<EventLog<*>>, count: Int, publish: suspend () -> Unit): List<ILoggingEvent> = runBlocking {
        val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            publish()
            val eventLogger = EventLogger(logs.toList())
            // A poll can come back empty while records are still on their way
            withTimeout(10.seconds) {
                var logged = 0
                while (logged < count) {
                    logged += eventLogger.runOnce()
                    delay(5)
                }
            }
            appender.list.toList()
        } finally {
            logger.detachAppender(appender)
        }
    }

    /** The JSON on the first line, ahead of any stack trace */
    private fun ILoggingEvent.json(): JsonNode = commerceObjectMapper.readTree(formattedMessage.lines().first())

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
        assertEquals(productId.toString(), json["payload"]["productId"].asText())
        assertEquals(1, json["payload"]["sequenceNumber"].asInt())
        assertEquals("2026-01-01T12:00:00Z", json["payload"]["createdAt"].asText())
        assertEquals(3, json["payload"]["quantity"].asInt())
    }

    @Test
    fun testLogsASkuAsItsText() {
        val created = Product.create(
            id = ProductId.random(),
            sku = "KIT-1001",
            texts = ProductTranslations.default("Lamp", "A lamp").unwrap().toInput(),
            attributes = emptyMap(),
            price = cents(100),
            createdAt = at
        ).unwrap()

        assertEquals("KIT-1001", logged(created).single().json()["payload"]["sku"].asText())
    }

    @Test
    fun testTypeComesFirst() {
        val logged = logged(CartsExpired(at, 2)).single()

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
                attributes = ProductAttributes.NONE,
                price = Money.usd(2500).unwrap()
            )
        ).single()

        val price = logged.json()["payload"]["price"]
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
                attributes = ProductAttributes.NONE,
                price = Money.usd(1).unwrap()
            )
        ).single()

        assertEquals("Lámpara", logged.json()["payload"]["translations"]["byLocale"]["es"]["name"].asText())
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
                attributes = ProductAttributes.NONE,
                price = Money.usd(1).unwrap()
            )
        ).single()

        assertEquals("Lamparita", logged.json()["payload"]["translations"]["byLocale"]["es-MX"]["name"].asText())
    }

    @Test
    fun testLogsServiceErrorsAsWarnings() {
        val cartId = CartId.random()

        val logged = logged(CartRefused(DomainCartNotFound(cartId))).single()

        assertEquals(Level.WARN, logged.level)
        assertEquals("CartRefused", logged.json()["type"].asText())
        assertEquals("CartNotFound", logged.json()["payload"]["error"]["type"].asText())
        assertEquals(cartId.toString(), logged.json()["payload"]["error"]["cartId"].asText())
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

        val errors = logged.json()["payload"]["errors"]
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
                idempotencyKey = "checkout-1:authorize",
                authorizationId = null,
                error = PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)
            )
        ).single()

        assertEquals(Level.WARN, logged.level)
        assertEquals("PaymentFailed", logged.json()["type"].asText())
        assertEquals("PaymentDeclined", logged.json()["payload"]["error"]["type"].asText())
        assertEquals("INSUFFICIENT_FUNDS", logged.json()["payload"]["error"]["reason"].asText())
    }

    @Test
    fun testLogsAnErrorWithNoFieldsByItsType() {
        val logged = logged(
            PaymentFailed(
                sequenceNumber = 1,
                createdAt = at,
                reference = "checkout-1",
                idempotencyKey = "checkout-1:authorize",
                authorizationId = null,
                error = PaymentUnavailable
            )
        ).single()

        assertEquals("PaymentUnavailable", logged.json()["payload"]["error"]["type"].asText())
    }

    @Test
    fun testLogsWhichDomainErrorAServicePassedOn() {
        val productId = ProductId.random()

        val logged = logged(ProductRefused(ProductVersionConflict(productId, 2, 2))).single()

        assertEquals("ProductRefused", logged.json()["type"].asText())
        assertEquals("ProductVersionConflict", logged.json()["payload"]["error"]["type"].asText())
        assertEquals(productId.toString(), logged.json()["payload"]["error"]["productId"].asText())
    }

    @Test
    fun testLogsCheckoutStatusesThatHaveNoFields() {
        val logged = logged(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Completed)),
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED)))
        )

        assertEquals("CheckoutClosed", logged[0].json()["payload"]["error"]["type"].asText())
        assertEquals("Completed", logged[0].json()["payload"]["error"]["status"].asText())
        assertEquals("Ended(reason=EXPIRED)", logged[1].json()["payload"]["error"]["status"].asText())
    }

    @Test
    fun testLogsBackgroundFailuresAsErrorsWithTheStackTraceAfterTheJson() {
        val logged = logged(CheckoutExpiryFailed(at, IllegalStateException("Sweep failed"))).single()

        assertEquals(Level.ERROR, logged.level)
        val json = logged.json()
        assertEquals("CheckoutExpiryFailed", json["type"].asText())
        assertEquals("java.lang.IllegalStateException: Sweep failed", json["payload"]["cause"].asText())
        assertFalse(json.has("stackTrace"))
        assertTrue(logged.formattedMessage.lines()[1].startsWith("java.lang.IllegalStateException: Sweep failed"))
    }

    @Test
    fun testFailureThatIsAlsoAServiceErrorIsStillLoggedAsAnError() {
        val error: ServiceError = CheckoutExpiryFailed(at, IllegalStateException("Sweep failed"))

        assertEquals(Level.ERROR, logged(error).single().level)
    }

    @Test
    fun testARecordThatCantBeReadIsLoggedAsAWarningAndLoggingContinues() {
        val log = UnreadableRecordLog(topics.operations, key = "broken", reason = "Unknown event")
        val logged = loggedFrom(listOf(log), count = 2) {
            log.publish(JsonMessages.operation(CartsExpired(at, 1), source = "broken"))
            log.publish(JsonMessages.operation(CartsExpired(at, 2), source = "test"))
        }

        assertEquals(Level.WARN, logged[0].level)
        assertEquals("operations p0@0 can't be read: Unknown event", logged[0].formattedMessage)
        assertEquals("CartsExpired", logged[1].json()["type"].asText())
    }

    @Test
    fun testLogsWhereADeadLetterIsAndWhatItHeld() = runBlocking {
        val event = StockRestocked(RestockId.random())
        topics.inventory.publish(event)
        val record = topics.inventory.readAll().toList().single()

        val json = logged(EventDeadLettered(at, group = "test", record, attempts = 10, lastError = "Down")).single().json()

        assertEquals("inventory", json["payload"]["record"]["log"].asText())
        assertEquals("p0@0", json["payload"]["record"]["position"].asText())
        assertEquals(event.key, json["payload"]["record"]["key"].asText())
        assertEquals(event.restockId.toString(), json["payload"]["record"]["event"]["restockId"].asText())
    }

    @Test
    fun testLeavesTheLevelOutOfTheJson() {
        assertFalse(logged(CartsExpired(at, 1)).single().json().has("level"))
    }

    @Test
    fun testLogsMessagesInOrder() {
        val logged = logged(CartsExpired(at, 1), CartsExpired(at, 2))

        assertEquals(listOf(1, 2), logged.map { it.json()["payload"]["expired"].asInt() })
    }

    @Test
    fun testLogsAnIntegrationEventAsInfoWithWhereItIsInItsLog() {
        val restockId = RestockId.random()
        val event = StockRestocked(restockId)

        val logged = loggedFrom(listOf(topics.inventory), count = 1) {
            topics.inventory.publish(event)
        }.single()

        assertEquals(Level.INFO, logged.level)
        val json = logged.json()
        assertEquals("StockRestocked", json["type"].asText())
        assertEquals("inventory", json["log"].asText())
        assertEquals("p0@0", json["position"].asText())
        assertEquals(restockId.toString(), json["payload"]["restockId"].asText())
    }

    @Test
    fun testLogsTheCorrelationIdARecordWasPublishedWithAndLeavesItOutWhenThereIsNone() {
        val correlationId = CorrelationId.random()

        val logged = loggedFrom(listOf(topics.inventory), count = 2) {
            withContext(correlationId) { topics.inventory.publish(StockRestocked(RestockId.random())) }
            topics.inventory.publish(StockRestocked(RestockId.random()))
        }

        assertEquals(correlationId.toString(), logged.first().json()["correlationId"].asText())
        assertFalse(logged.last().json().has("correlationId"))
    }

    /** Simulates a log the broker can't serve, whose every poll throws */
    private class UnreachableLog<E : Any>(private val delegate: EventLog<E>) : EventLog<E> by delegate {
        override fun consumer(group: String): EventConsumer<E> =
            object : EventConsumer<E> by delegate.consumer(group) {
                override suspend fun poll(max: Int, wait: Duration): List<List<LogRecord<E>>> =
                    throw IllegalStateException("The broker is unreachable")
            }
    }

    @Test
    fun testWhenRunningALogThatCantBeReadIsLoggedAsAnErrorAndTheOthersCarryOn() = runBlocking {
        val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        val unreachable = UnreachableLog(topics.operations)
        val working = topics.inventory
        val job = EventLogger(listOf(unreachable, working), pollInterval = 10.milliseconds).launchIn(this)
        try {
            working.publish(StockRestocked(RestockId.random()))

            // Appending holds the appender's lock, so a copy taken under it is whole
            fun logged() = synchronized(appender) { appender.list.toList() }
            withTimeout(5.seconds) {
                while (logged().none { it.level == Level.INFO } || logged().count { it.level == Level.ERROR } < 2) {
                    delay(5)
                }
            }
            assertEquals("Logging operations failed, and will be tried again", logged().first { it.level == Level.ERROR }.formattedMessage)
        } finally {
            job.cancel()
            logger.detachAppender(appender)
        }
    }
}
