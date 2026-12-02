package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.AuthorizationClosed
import io.dfox.commerce.domain.payments.Capture
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentError
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.RefundExceedsCapture
import io.dfox.commerce.domain.payments.RefundRefused
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsPaymentProcessor
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** The fake payment processor's calls answered through Kafka Streams, on a real broker */
class StreamsPaymentProcessorTest {

    private val logs = TestLogs()
    // Its webhooks' topic is still its record, so it's made first, as KafkaTopics makes it
    private val webhooksLog = logs.log(TopicSpecs.paymentWebhooks)
    private val nodes = mutableListOf<StreamsAggregates>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val amount = Money.usd(1999).unwrap()
    private val succeedingCard = PaymentMethod(FakeProcessorRules.SUCCEEDS)

    @AfterTest
    fun close() {
        scope.cancel()
        nodes.forEach { it.close() }
        logs.close()
    }

    private suspend fun node(): StreamsPaymentProcessor =
        StreamsAggregates(logs.config, createTempDirectory("aggregates-test"), waitLimit = 1.minutes, clock = { at })
            .also { aggregates ->
                nodes.add(aggregates)
                aggregates.start(scope)
            }
            .let(::StreamsPaymentProcessor)

    @Test
    fun `a repeated call is answered as the first was and a capture closes its authorization`() = runBlocking {
        val processor = node()
        val authorization = processor.authorize(amount, succeedingCard, "checkout-1", "authorize").unwrap()

        assertEquals(authorization, processor.authorize(amount, succeedingCard, "checkout-1", "authorize").unwrap())
        assertEquals(listOf(authorization), processor.findAuthorizations("checkout-1").unwrap())
        assertEquals(StreamsPaymentProcessor.Status.AUTHORIZED, processor.findStatus(authorization.id))

        val capture = processor.capture(authorization.id, "capture").unwrap()

        assertEquals(capture, processor.findCapture("checkout-1").unwrap())
        assertEquals(emptyList(), processor.findAuthorizations("checkout-1").unwrap())
        assertEquals(StreamsPaymentProcessor.Status.CAPTURED, processor.findStatus(authorization.id))
        assertEquals(AuthorizationClosed(authorization.id), processor.void(authorization.id, "void").getError())
        assertEquals(3, webhooksLog.readAll().toList().size)
    }

    @Test
    fun `refunds up to the capture and each test card does as its name says`() = runBlocking {
        val processor = node()
        val capture = processor.capture(processor.authorize(amount, succeedingCard, "checkout-1", "authorize").unwrap().id, "capture").unwrap()
        val half = Money.usd(1000).unwrap()

        val _ = processor.refund(capture.id, half, "return-1", "refund-1").unwrap()

        assertEquals(
            RefundExceedsCapture(capture.id, refundable = Money.usd(999).unwrap(), requested = half),
            processor.refund(capture.id, half, "return-2", "refund-2").getError()
        )
        val refundFails = processor.authorize(amount, PaymentMethod(FakeProcessorRules.REFUND_FAILS), "checkout-2", "authorize-2").unwrap()
        val unrefundable = processor.capture(refundFails.id, "capture-2").unwrap()
        assertEquals(RefundRefused(unrefundable.id), processor.refund(unrefundable.id, half, "return-3", "refund-3").getError())
        assertEquals(
            PaymentDeclined(DeclineReason.CARD_DECLINED),
            processor.authorize(amount, PaymentMethod("pm_card_chargeDeclined"), "checkout-3", "authorize-3").getError()
        )
    }

    @Test
    fun `two nodes capturing one authorization at once capture it once`() = runBlocking {
        val first = node()
        val second = node()
        val authorization = first.authorize(amount, succeedingCard, "checkout-1", "authorize").unwrap()

        val captures: List<Result<Capture, PaymentError>> = listOf(first, second)
            .mapIndexed { n, processor -> async(Dispatchers.Default) { processor.capture(authorization.id, "capture-$n") } }
            .map { it.await() }

        assertEquals(1, captures.count { it.isOk })
        assertEquals(listOf(AuthorizationClosed(authorization.id)), captures.mapNotNull { it.getError() })
    }
}
