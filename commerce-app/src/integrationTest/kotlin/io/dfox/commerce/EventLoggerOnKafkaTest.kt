package io.dfox.commerce

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.http.commerceObjectMapper
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.parallel.Isolated
import org.slf4j.LoggerFactory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.seconds

/**
 * The logger reading a real topic, as a node runs it. How it writes each kind of record is tested
 * against mocked logs, in EventLoggerTest.
 */
// Run alone, since while another class's first logger is still being set up, SLF4J hands out stand-ins, which this can't add an appender to
@Isolated
class EventLoggerOnKafkaTest {

    // One partition, so the first record is at p0@0
    private val servers = TestServers(partitions = 1)

    @AfterTest
    fun closeServers() = servers.close()

    @Test
    fun `logs what reaches a topic with where it is`() = runBlocking {
        val logger = LoggerFactory.getLogger("io.dfox.commerce.EventLogger") as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        logger.addAppender(appender)
        try {
            val inventory = servers.log(TopicSpecs.inventory)
            val restocked = StockRestocked(RestockId.random())
            val _ = inventory.publish(restocked)
            val eventLogger = EventLogger(listOf(inventory))

            // A poll can come back empty while the record is still on its way
            withTimeout(10.seconds) {
                while (eventLogger.runOnce() == 0) {
                    delay(5)
                }
            }

            val json = commerceObjectMapper.readTree(appender.list.single().formattedMessage)
            assertEquals("StockRestocked", json["type"].asText())
            assertEquals("inventory", json["log"].asText())
            assertEquals("p0@0", json["position"].asText())
            assertEquals(restocked.restockId.toString(), json["payload"]["restockId"].asText())
        } finally {
            logger.detachAppender(appender)
        }
    }
}
