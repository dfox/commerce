package io.dfox.commerce

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.messaging.EventConsumer
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.infrastructure.messaging.EventDeadLettered
import io.dfox.commerce.infrastructure.messaging.JsonMessages
import io.dfox.commerce.infrastructure.messaging.CorrelationId
import io.dfox.commerce.infrastructure.messaging.Via
import io.dfox.commerce.service.Actor
import io.dfox.commerce.domain.sales.checkout.CheckoutClosed
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.service.backoffice.AdminServiceError.ProductRefused
import io.dfox.commerce.domain.sales.cart.CartNotFound as DomainCartNotFound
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
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.slf4j.LoggerFactory
import java.util.Locale
import java.math.BigDecimal
import org.junit.jupiter.api.parallel.Isolated
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

// Run alone, since while another class's first logger is still being set up, SLF4J hands out stand-ins, which this can't add an appender to
@Isolated
class EventLoggerTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    /** The position of the [offset]th record in partition 0, named as the log on Kafka names it */
    private fun position(offset: Int): LogPosition =
        mockk<LogPosition> { every { this@mockk.toString() } returns "p0@$offset" }

    /** A record of [event] at [offset] in [log], published for [correlationId] if it's given */
    private fun record(log: String, event: Any, offset: Int = 0, correlationId: CorrelationId? = null): LogRecord<Any> =
        LogRecord(log, position(offset), key = "key-$offset", Ok(event), correlationId)

    /** [message] as the application puts it on its topics: a service's as an operation, and an event on its family's */
    private fun recordOf(message: Any, offset: Int): LogRecord<Any> =
        when (message) {
            is ServiceEvent, is ServiceError -> record("operations", JsonMessages.operation(message, source = "test"), offset)
            is ProductEvent -> record("products", message, offset)
            is InventoryEvent -> record("stock", message, offset)
            is InventoryIntegrationEvent -> record("inventory", message, offset)
            is PaymentEvent -> record("paymentWebhooks", message, offset)
            else -> throw IllegalArgumentException("No topic for $message")
        }

    /** Logs [messages], each in turn on the topic the application would put it on */
    private fun logged(vararg messages: Any): List<ILoggingEvent> =
        loggedFrom(messages.mapIndexed { offset, message -> recordOf(message, offset) })

    /** A log of [records], each list one poll, which the logger reads as its group */
    private fun logOf(name: String, vararg polls: List<LogRecord<Any>>): EventLog<Any> {
        val consumer = mockk<EventConsumer<Any>>()
        val waiting = polls.map { listOf(it) }.toMutableList()
        // A poll with nothing to hand over waits, as a real one does, rather than letting a running logger spin
        coEvery { consumer.poll(any(), any()) } coAnswers {
            waiting.removeFirstOrNull() ?: emptyList<List<LogRecord<Any>>>().also { delay(10) }
        }
        coEvery { consumer.acknowledge(any()) } returns Unit
        val log = mockk<EventLog<Any>>()
        every { log.name } returns name
        every { log.consumer("logger") } returns consumer
        return log
    }

    /** What the logger logs from [records], each log's read in one poll */
    private fun loggedFrom(records: List<LogRecord<Any>>): List<ILoggingEvent> =
        withLogged { _ ->
            val logs = records.groupBy { it.log }.map { (name, inLog) -> logOf(name, inLog) }
            val _ = EventLogger(logs).runOnce()
        }

    /** What the logger logs while [run] runs, which is given what it has logged so far */
    private fun withLogged(run: suspend (soFar: () -> List<ILoggingEvent>) -> Unit): List<ILoggingEvent> = runBlocking {
        val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        // Appending holds the appender's lock, so a copy taken under it is whole
        val soFar = { synchronized(appender) { appender.list.toList() } }
        logger.addAppender(appender)
        try {
            run(soFar)
            soFar()
        } finally {
            logger.detachAppender(appender)
        }
    }

    /** The JSON on the first line, ahead of any stack trace */
    private fun ILoggingEvent.json(): JsonNode = commerceObjectMapper.readTree(formattedMessage.lines().first())

    @Test
    fun `logs events as info in JSON with their type`() {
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
    fun `logs a SKU as its text`() {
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
    fun `type comes first`() {
        val logged = logged(CartsExpired(at, 2)).single()

        assertEquals("type", logged.json().fieldNames().next())
    }

    @Test
    fun `logs money in JSON`() {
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
    fun `logs translations by language`() {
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
    fun `logs a locale as its tag`() {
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
    fun `logs service errors as warnings`() {
        val cartId = CartId.random()

        val logged = logged(CartRefused(DomainCartNotFound(cartId))).single()

        assertEquals(Level.WARN, logged.level)
        assertEquals("CartRefused", logged.json()["type"].asText())
        assertEquals("CartNotFound", logged.json()["payload"]["error"]["type"].asText())
        assertEquals(cartId.toString(), logged.json()["payload"]["error"]["cartId"].asText())
        assertNull(logged.throwableProxy)
    }

    @Test
    fun `logs which validation errors a product had`() {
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
    fun `logs a payment failure as a warning saying which error`() {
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
    fun `logs an error with no fields by its type`() {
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
    fun `logs which domain error a service passed on`() {
        val productId = ProductId.random()

        val logged = logged(ProductRefused(ProductVersionConflict(productId, 2, 2))).single()

        assertEquals("ProductRefused", logged.json()["type"].asText())
        assertEquals("ProductVersionConflict", logged.json()["payload"]["error"]["type"].asText())
        assertEquals(productId.toString(), logged.json()["payload"]["error"]["productId"].asText())
    }

    @Test
    fun `logs checkout statuses that have no fields`() {
        val logged = logged(
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Completed)),
            CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED)))
        )

        assertEquals("CheckoutClosed", logged[0].json()["payload"]["error"]["type"].asText())
        assertEquals("Completed", logged[0].json()["payload"]["error"]["status"].asText())
        assertEquals("Ended(reason=EXPIRED)", logged[1].json()["payload"]["error"]["status"].asText())
    }

    @Test
    fun `logs background failures as errors with the stack trace after the JSON`() {
        val logged = logged(CheckoutExpiryFailed(at, IllegalStateException("Sweep failed"))).single()

        assertEquals(Level.ERROR, logged.level)
        val json = logged.json()
        assertEquals("CheckoutExpiryFailed", json["type"].asText())
        assertEquals("java.lang.IllegalStateException: Sweep failed", json["payload"]["cause"].asText())
        assertFalse(json.has("stackTrace"))
        assertTrue(logged.formattedMessage.lines()[1].startsWith("java.lang.IllegalStateException: Sweep failed"))
    }

    @Test
    fun `failure that is also a service error is still logged as an error`() {
        val error: ServiceError = CheckoutExpiryFailed(at, IllegalStateException("Sweep failed"))

        assertEquals(Level.ERROR, logged(error).single().level)
    }

    @Test
    fun `a record that can't be read is logged as a warning and logging continues`() {
        val unreadable = LogRecord<Any>("operations", position(0), key = "broken", Err(EventDecodeFailed("Unknown event")), correlationId = null)
        val logged = loggedFrom(listOf(unreadable, recordOf(CartsExpired(at, 2), offset = 1)))

        assertEquals(Level.WARN, logged[0].level)
        assertEquals("operations p0@0 can't be read: Unknown event", logged[0].formattedMessage)
        assertEquals("CartsExpired", logged[1].json()["type"].asText())
    }

    @Test
    fun `logs where a dead letter is and what it held`() {
        val event = StockRestocked(RestockId.random())
        val record = LogRecord("inventory", position(0), event.key, Ok(event), correlationId = null)

        val json = logged(EventDeadLettered(at, group = "test", record, attempts = 10, lastError = "Down")).single().json()

        assertEquals("inventory", json["payload"]["record"]["log"].asText())
        assertEquals("p0@0", json["payload"]["record"]["position"].asText())
        assertEquals(event.key, json["payload"]["record"]["key"].asText())
        assertEquals(event.restockId.toString(), json["payload"]["record"]["event"]["restockId"].asText())
    }

    @Test
    fun `leaves the level out of the JSON`() {
        assertFalse(logged(CartsExpired(at, 1)).single().json().has("level"))
    }

    @Test
    fun `logs messages in order`() {
        val logged = logged(CartsExpired(at, 1), CartsExpired(at, 2))

        assertEquals(listOf(1, 2), logged.map { it.json()["payload"]["expired"].asInt() })
    }

    @Test
    fun `logs an integration event as info with where it is in its log`() {
        val restockId = RestockId.random()

        val logged = logged(StockRestocked(restockId)).single()

        assertEquals(Level.INFO, logged.level)
        val json = logged.json()
        assertEquals("StockRestocked", json["type"].asText())
        assertEquals("inventory", json["log"].asText())
        assertEquals("p0@0", json["position"].asText())
        assertEquals(restockId.toString(), json["payload"]["restockId"].asText())
    }

    @Test
    fun `logs the correlation ID a record was published with and leaves it out when there is none`() {
        val correlationId = CorrelationId.random()

        val logged = loggedFrom(
            listOf(
                record("inventory", StockRestocked(RestockId.random()), offset = 0, correlationId),
                record("inventory", StockRestocked(RestockId.random()), offset = 1)
            )
        )

        assertEquals(correlationId.toString(), logged.first().json()["correlationId"].asText())
        assertFalse(logged.last().json().has("correlationId"))
    }

    @Test
    fun `logs who a record was for and what wrote it and leaves them out when there are none`() {
        val shopperId = ShopperId.random()

        val logged = loggedFrom(
            listOf(
                LogRecord(
                    log = "inventory",
                    position = position(0),
                    key = "key-0",
                    event = Ok(StockRestocked(RestockId.random())),
                    correlationId = null,
                    actor = Actor.Shopper(shopperId),
                    via = Via("inventory-from-sales")
                ),
                record("inventory", StockRestocked(RestockId.random()), offset = 1)
            )
        )

        assertEquals("shopper:$shopperId", logged.first().json()["actor"].asText())
        assertEquals("inventory-from-sales", logged.first().json()["via"].asText())
        assertFalse(logged.last().json().has("actor"))
        assertFalse(logged.last().json().has("via"))
    }

    @Test
    fun `when running a log that can't be read is logged as an error and the others carry on`() = runBlocking {
        val unreachable = mockk<EventLog<Any>>()
        val failing = mockk<EventConsumer<Any>>()
        every { unreachable.name } returns "operations"
        every { unreachable.consumer("logger") } returns failing
        coEvery { failing.poll(any(), any()) } throws IllegalStateException("The broker is unreachable")
        val working = logOf("inventory", listOf(record("inventory", StockRestocked(RestockId.random()))))

        val logged = withLogged { loggedSoFar ->
            coroutineScope {
                val job = EventLogger(listOf(unreachable, working), pollInterval = 10.milliseconds).launchIn(this)
                withTimeout(5.seconds) {
                    // Logging is under way once the working log's record is logged and the other has failed twice
                    while (loggedSoFar().none { it.level == Level.INFO } || loggedSoFar().count { it.level == Level.ERROR } < 2) {
                        delay(5)
                    }
                }
                job.cancel()
            }
        }

        assertEquals("Logging operations failed, and will be tried again", logged.first { it.level == Level.ERROR }.formattedMessage)
    }
}
