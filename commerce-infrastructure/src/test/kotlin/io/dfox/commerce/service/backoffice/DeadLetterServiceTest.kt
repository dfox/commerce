package io.dfox.commerce.service.backoffice

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterClosed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterDismissed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayFailed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterStatus
import io.dfox.commerce.domain.operations.deadletter.DeadLettered
import io.dfox.commerce.domain.operations.deadletter.DismissalReason
import io.dfox.commerce.domain.operations.deadletter.EarlierDeadLetterWaiting
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.operations.deadletter.EventSourcedDeadLetterRepository
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.backoffice.DeadLetterServiceError.*
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.Required
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class DeadLetterServiceTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private var at = Instant.parse("2026-01-01T12:00:00Z")

    private val topic = servers.log(TopicSpecs.deadLetters)

    private val repository = EventSourcedDeadLetterRepository(storeIn(topic), servers.store)

    private val serviceLog = RecordingServiceLog()

    /** Simulates handing a record over again, failing for the reason given for its position, if any */
    private class ScriptedReplayer : DeadLetterReplayer {
        val failures = mutableMapOf<String, String>()
        val replayed = mutableListOf<String>()

        override suspend fun replay(deadLetter: DeadLetter): Result<Unit, ReplayFailure> {
            replayed.add(deadLetter.position)
            return failures[deadLetter.position]?.let { Err(ReplayFailure(it)) } ?: Ok(Unit)
        }
    }

    private val replayer = ScriptedReplayer()

    private val service = DeadLetterService(repository, replayer, serviceLog, clock = { at })

    /** A dead letter from [subscription] at [position], set aside a minute after the one before */
    private suspend fun record(position: String, key: String = position, subscription: String = "inventory-from-sales"): DeadLetter {
        at += 1.minutes
        return service.record(
            subscription,
            source = "sales",
            position,
            key,
            eventType = "ReturnAccepted",
            reason = "InventoryRefused",
            attempts = 10
        ).unwrap()
    }

    @Test
    fun testARecordedDeadLetterWaitsInTheListOldestFirstAndIsCountedForItsSubscription() = runBlocking {
        val first = record("0@1")
        val second = record("0@2", subscription = "payments-from-sales")

        assertEquals(listOf(first, second), service.findWaiting().items)
        assertEquals(mapOf("inventory-from-sales" to 1, "payments-from-sales" to 1), repository.countWaiting())
        val _ = assertIs<DeadLettered>(topic.events().single { it.deadLetterId == first.id })
    }

    @Test
    fun testAReplayThatWorksClosesItAndTakesItOffTheList() = runBlocking {
        val deadLetter = record("0@1")

        val replayed = service.replay(deadLetter.id).unwrap()

        assertEquals(DeadLetterStatus.Replayed(at), replayed.status)
        assertEquals(listOf("0@1"), replayer.replayed)
        assertEquals(emptyList(), service.findWaiting().items)
        assertEquals(emptyMap(), repository.countWaiting())
        val _ = assertIs<DeadLetterReplayed>(topic.events().last())
    }

    @Test
    fun testAReplayThatFailsIsRecordedAndReportedAndTheDeadLetterKeepsWaiting() = runBlocking {
        val deadLetter = record("0@1")
        replayer.failures["0@1"] = "Can't be read: unknown type"

        val error = assertIs<ReplayFailed>(service.replay(deadLetter.id).getError())

        assertEquals("Can't be read: unknown type", error.reason)
        assertEquals(1, error.deadLetter.failedReplays)
        assertEquals(listOf(error.deadLetter), service.findWaiting().items)
        assertEquals(listOf<ServiceError>(error), serviceLog.errors)
        val _ = assertIs<DeadLetterReplayFailed>(topic.events().last())
    }

    @Test
    fun testALaterDeadLetterWithTheSameKeyWaitsForTheEarlierOne() = runBlocking {
        val earlier = record("0@1", key = "order-1")
        val later = record("0@5", key = "order-1")
        val other = record("1@3", key = "order-2")

        assertEquals(DeadLetterRefused(EarlierDeadLetterWaiting(earlier.id)), service.replay(later.id).getError())
        assertEquals(DeadLetterStatus.Replayed(at), service.replay(other.id).unwrap().status)
        assertEquals(listOf("1@3"), replayer.replayed)

        val _ = service.replay(earlier.id).unwrap()
        assertEquals(DeadLetterStatus.Replayed(at), service.replay(later.id).unwrap().status)
    }

    @Test
    fun testAClosedDeadLetterIsNeitherReplayedNorDismissedAgain() = runBlocking {
        val deadLetter = record("0@1")
        val replayed = service.replay(deadLetter.id).unwrap()

        assertEquals(DeadLetterRefused(DeadLetterClosed(replayed.status)), service.replay(deadLetter.id).getError())
        assertEquals(DeadLetterRefused(DeadLetterClosed(replayed.status)), service.dismiss(deadLetter.id, "Done").getError())
        assertEquals(listOf("0@1"), replayer.replayed)
    }

    @Test
    fun testDismissingNeedsAReasonAndSetsTheDeadLetterAsideWithoutReplayingIt() = runBlocking {
        val deadLetter = record("0@1")

        assertEquals(InvalidDismissalReason(FieldInvalid("reason", Required)), service.dismiss(deadLetter.id, " ").getError())
        val dismissed = service.dismiss(deadLetter.id, "Refunded by hand").unwrap()

        assertEquals(DeadLetterStatus.Dismissed(DismissalReason.of("Refunded by hand").unwrap(), at), dismissed.status)
        assertEquals(emptyList(), replayer.replayed)
        assertEquals(emptyList(), service.findWaiting().items)
        val _ = assertIs<DeadLetterDismissed>(topic.events().last())
    }

    @Test
    fun testReplayingASubscriptionsDeadLettersGoesOldestFirstAndHoldsBackAKeyThatFailsAgain() = runBlocking {
        val _ = record("0@1", key = "order-1")
        val _ = record("0@2", key = "order-2")
        val _ = record("0@3", key = "order-1")
        val _ = record("0@4", key = "order-3", subscription = "payments-from-sales")
        replayer.failures["0@1"] = "InventoryRefused"

        val run = service.replayWaiting("inventory-from-sales")

        assertEquals(ReplayRunView(replayed = 1, failed = 1, skipped = 1), run)
        assertEquals(listOf("0@1", "0@2"), replayer.replayed)
        assertEquals(listOf("0@1", "0@3", "0@4"), service.findWaiting().items.map { it.position })
        assertEquals(DeadLettersReplayed(at, "inventory-from-sales", run), serviceLog.events.single())
    }

    @Test
    fun testARecordASubscriptionGaveUpOnIsHandledWhenReplayedOnceItCanBe() = runBlocking {
        // A log of its own, which gives up on a record after one attempt
        TestServers(retryDelay = Duration.ZERO, maxAttempts = 1, clock = { at }).use { gaveUp ->
            val inventory = gaveUp.log(TopicSpecs.inventory)
            val handled = mutableListOf<InventoryIntegrationEvent>()
            var refusing = true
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
            val replaying = DeadLetterService(repository, replayer = messaging, serviceLog, clock = { at })
            val restocked = StockRestocked(RestockId.random())
            inventory.publish(restocked)

            messaging.runUntilSettled()
            val deadLetter = replaying.findWaiting().items.single()
            assertEquals(1, messaging.findStatus().subscriptions.single().deadLetters)

            // Whatever was wrong is put right, such as a fix being deployed
            refusing = false
            val _ = replaying.replay(deadLetter.id).unwrap()

            assertEquals(listOf<InventoryIntegrationEvent>(restocked), handled)
            assertEquals(0, messaging.findStatus().subscriptions.single().deadLetters)
        }
    }

    private data object ReturnNotFound : ServiceError
}
