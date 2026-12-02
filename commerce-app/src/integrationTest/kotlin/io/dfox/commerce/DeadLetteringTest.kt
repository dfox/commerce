package io.dfox.commerce

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.SaleRecorded
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.UnreadableRecordLog
import io.dfox.commerce.infrastructure.messaging.topics
import com.github.michaelbull.result.unwrap
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

/** What [Dependencies] makes of a record that a subscription keeps failing to handle */
class DeadLetteringTest {

    // A failed record is tried twice, a moment apart, before it's set aside
    private val servers = TestServers(retryDelay = 50.milliseconds, maxAttempts = 2)

    @AfterTest
    fun closeServers() = servers.close()

    @Test
    fun `a record no subscription can read becomes a dead letter for each, waiting for a person`() = runBlocking {
        val sale = SaleRecorded(OrderId.random(), lines = emptyList(), total = Money.usd(0).unwrap())
        val sales = UnreadableRecordLog(servers.log(TopicSpecs.sales), key = sale.key)
        val dependencies = servers.dependencies(topics = servers.topics(sales = sales))
        val _ = sales.publish(sale)

        // Settling leaves a record waiting to be tried again, so it settles until the record is set aside
        val waiting = withTimeout(30.seconds) {
            var found = dependencies.deadLetterService.findWaiting().items
            while (found.isEmpty()) {
                dependencies.messaging.runUntilSettled()
                found = dependencies.deadLetterService.findWaiting().items
            }
            found
        }
        waiting.forEach { deadLetter ->
            assertEquals("sales", deadLetter.source)
            assertEquals(sale.key, deadLetter.key)
            assertEquals(null, deadLetter.eventType)
            assertEquals(2, deadLetter.attempts)
        }
    }
}
