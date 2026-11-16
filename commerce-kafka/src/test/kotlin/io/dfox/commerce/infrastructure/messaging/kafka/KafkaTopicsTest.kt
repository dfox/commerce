package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.CountingClaims
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.domain.sales.published.SalesLine
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.toList
import org.apache.kafka.common.config.ConfigResource
import org.apache.kafka.common.config.TopicConfig
import kotlin.test.Test
import kotlin.time.Duration.Companion.milliseconds
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.coroutines.delay
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class KafkaTopicsTest {

    private val config = KafkaTestBroker.config()

    private val claims = CountingClaims()

    @Test
    fun testAnEventGoesThroughTheBrokerAndComesBackAsItWas() = runBlocking {
        val productId = ProductId.random()
        val sale = SaleRecorded(
            OrderId.random(),
            lines = listOf(SalesLine(productId, quantity = 2, lineTotal = Money.usd(2000).unwrap())),
            total = Money.usd(2000).unwrap()
        )
        val added = CartItemAdded(
            CartId.random(),
            sequenceNumber = 1,
            createdAt = Instant.parse("2026-01-01T12:00:00.123456789Z"),
            productId,
            productVersion = 0,
            quantity = 2
        )

        KafkaTopics.open(config, reset = true, claims).use { topics ->
            topics.sales.publish(sale)
            topics.carts.publish(added)

            assertEquals(listOf(sale), topics.sales.readAll().toList().map { it.event.unwrap() })
            assertEquals(listOf(added), topics.carts.readAll().toList().map { it.event.unwrap() })
        }
    }

    @Test
    fun testResettingDeletesWhatEachTopicAndGroupHadBefore() = runBlocking {
        val sale = SaleRecorded(OrderId.random(), lines = emptyList(), total = Money.usd(0).unwrap())
        KafkaTopics.open(config, reset = true, claims).use { topics ->
            topics.sales.publish(sale)
            val consumer = topics.sales.consumer("reader")
            val _ = consumer.poll(max = 10, wait = 5.seconds)
        }

        KafkaTopics.open(config, reset = true, claims).use { topics ->
            assertEquals(emptyList(), topics.sales.readAll().toList())
            // Only the claim marker opening wrote to each partition, which a group that kept its place would be past
            assertEquals(config.partitions.toLong(), topics.sales.consumer("reader").progress().backlog)
        }
    }

    @Test
    fun testOpeningWithoutAResetKeepsWhatWasThere() = runBlocking {
        val sale = SaleRecorded(OrderId.random(), lines = emptyList(), total = Money.usd(0).unwrap())
        KafkaTopics.open(config, reset = true, claims).use { topics -> topics.sales.publish(sale) }

        KafkaTopics.open(config, reset = false, claims).use { topics ->
            assertEquals(listOf(sale), topics.sales.readAll().toList().map { it.event.unwrap() })
        }
    }

    /**
     * What the broker keeps of [name], in milliseconds, once it shows [expected]. A topic's config
     * can be described by a broker that hasn't caught up with the latest change, so it's read again
     * for a while before giving up.
     */
    private suspend fun retentionOf(name: String, expected: String): String =
        withTimeoutOrNull(10.seconds) {
            var retention = retentionOf(name)
            while (retention != expected) {
                delay(100.milliseconds)
                retention = retentionOf(name)
            }
            retention
        } ?: retentionOf(name)

    private fun retentionOf(name: String): String {
        val resource = ConfigResource(ConfigResource.Type.TOPIC, config.prefix + name)
        return KafkaTestBroker.connection.admin.describeConfigs(listOf(resource)).all().get()
            .getValue(resource).get(TopicConfig.RETENTION_MS_CONFIG).value()
    }

    @Test
    fun testTheStateTopicsKeepEveryRecordAndOperationsKeepsAWeek() = runBlocking {
        KafkaTopics.open(config, reset = true, claims).close()
        // A topic from before keeps what it had, so opening again must set its retention as well
        KafkaTestBroker.connection.configureTopic(config.prefix + "sales", mapOf(TopicConfig.RETENTION_MS_CONFIG to "1000"))

        KafkaTopics.open(config, reset = false, claims).close()

        assertEquals("-1", retentionOf("sales", expected = "-1"))
        assertEquals("-1", retentionOf("carts", expected = "-1"))
        val week = 7.days.inWholeMilliseconds.toString()
        assertEquals(week, retentionOf("operations", expected = week))
    }
}
