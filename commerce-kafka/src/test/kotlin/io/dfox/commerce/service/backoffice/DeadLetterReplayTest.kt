package io.dfox.commerce.service.backoffice

import io.dfox.commerce.infrastructure.messaging.kafka.StreamsDeadLetterRepository
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.backoffice.DeadLetterServiceError.*
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Instant

/**
 * A subscription on a real log giving up on a record, and handling it once it's replayed. What a
 * person does with dead letters is tested with mocks, in commerce-core's DeadLetterServiceTest.
 */
class DeadLetterReplayTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private val serviceLog = RecordingServiceLog()

    @Test
    fun `a record a subscription gave up on is handled when replayed once it can be`() = runBlocking {
        // A log of its own, which gives up on a record after one attempt
        TestLogs(retryDelay = Duration.ZERO, maxAttempts = 1, clock = { at }).use { logs ->
            val inventory = logs.log(TopicSpecs.inventory)
            val repository = StreamsDeadLetterRepository(logs.aggregates())
            val handled = mutableListOf<InventoryIntegrationEvent>()
            var refusing = true
            // The service replays through the subscriptions, which record what they give up on through the service
            lateinit var service: DeadLetterService
            val subscription = Subscription(
                name = "sales-from-inventory",
                inventory,
                serviceLog,
                deadLetters = { deadLettered ->
                    val record = deadLettered.record
                    val _ = service.record(
                        deadLettered.group,
                        source = record.log,
                        position = record.position.encoded(),
                        key = record.key,
                        eventType = "StockRestocked",
                        reason = deadLettered.lastError,
                        attempts = deadLettered.attempts
                    )
                }
            ) { event ->
                if (refusing) Err(ReturnNotFound) else Ok(Unit).also { handled.add(event) }
            }
            val messaging = Messaging(listOf(subscription), repository)
            service = DeadLetterService(repository, replayer = messaging, serviceLog, clock = { at })
            val restocked = StockRestocked(RestockId.random())
            inventory.publish(restocked)

            messaging.runUntilSettled()
            val deadLetter = service.findWaiting().items.single()
            assertEquals(1, messaging.findStatus().subscriptions.single().deadLetters)

            // Whatever was wrong is put right, such as a fix being deployed
            refusing = false
            val _ = service.replay(deadLetter.id).unwrap()

            assertEquals(listOf<InventoryIntegrationEvent>(restocked), handled)
            assertEquals(0, messaging.findStatus().subscriptions.single().deadLetters)
        }
    }

    private data object ReturnNotFound : ServiceError
}
