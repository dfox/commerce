package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.domain.operations.deadletter.DeadLettered
import io.dfox.commerce.domain.operations.deadletter.DismissalReason
import io.dfox.commerce.domain.payments.RefundAlreadyRecorded
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsRefundRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import io.dfox.commerce.domain.operations.deadletter.DeadLetterAlreadyExists
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterVersionConflict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Refunds' outcomes and dead letters saved through Kafka Streams, on a real broker */
class StreamsRefundAndDeadLetterRepositoryTest {

    private val logs = TestLogs()
    // Their topics are still where they're saved, so they're made first, as KafkaTopics makes them
    private val paymentsLog = logs.log(TopicSpecs.payments)
    private val deadLettersLog = logs.log(TopicSpecs.deadLetters)
    private val nodes = mutableListOf<StreamsAggregates>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @AfterTest
    fun close() {
        scope.cancel()
        nodes.forEach { it.close() }
        logs.close()
    }

    private suspend fun node(): StreamsAggregates =
        StreamsAggregates(logs.config, createTempDirectory("aggregates-test"), waitLimit = 1.minutes)
            .also { aggregates ->
                nodes.add(aggregates)
                aggregates.start(scope)
            }

    /** A dead letter from [subscription] about [key], set aside [minutesAfter] minutes after noon, with an ID in its subscription's partition */
    private fun deadLettered(deadLetters: DeadLetterRepository, subscription: String, key: String, minutesAfter: Int): DeadLettered =
        DeadLetter.create(
            deadLetters.newId(subscription),
            subscription,
            source = "carts",
            position = "p0@$minutesAfter",
            key,
            eventType = null,
            reason = "Failed",
            attempts = 3,
            at = at + minutesAfter.minutes
        )

    @Test
    fun `a refund's first outcome stands and is published once`() = runBlocking {
        val refunds = StreamsRefundRepository(node())
        val rejected = RefundRejected("return-1")

        refunds.save(rejected).unwrap()

        assertEquals(RefundAlreadyRecorded("return-1"), refunds.save(rejected).getError())
        assertEquals(rejected, refunds.findByReference("return-1"))
        assertEquals(listOf(rejected), paymentsLog.readAll().toList().map { it.event.unwrap() })
    }

    @Test
    fun `dead letters wait oldest first and each subscription counts those waiting`() = runBlocking {
        val deadLetters = StreamsDeadLetterRepository(node())
        val older = deadLettered(deadLetters, "stock", key = "a", minutesAfter = 1)
        val newer = deadLettered(deadLetters, "stock", key = "a", minutesAfter = 2)
        val other = deadLettered(deadLetters, "refunds", key = "b", minutesAfter = 3)
        listOf(newer, other, older).forEach { deadLetters.save(it).unwrap() }

        assertEquals(mapOf("stock" to 2, "refunds" to 1), deadLetters.countWaiting())
        assertEquals(listOf(older.deadLetterId, newer.deadLetterId, other.deadLetterId), deadLetters.findWaiting(after = null, size = 10).items.map { it.id })
        val first = deadLetters.findWaiting("stock", after = null, size = 1)
        assertEquals(listOf(newer.deadLetterId), deadLetters.findWaiting("stock", first.next, size = 1).items.map { it.id })
        assertEquals(older.deadLetterId, deadLetters.findOldestWaiting("stock", "a")?.id)

        val reason = DismissalReason.of("Handled by hand").unwrap()
        deadLetters.save(DeadLetter.applyCreate(older).dismiss(reason, at).unwrap()).unwrap()
        deadLetters.save(DeadLetter.applyCreate(other).dismiss(reason, at).unwrap()).unwrap()

        assertEquals(mapOf("stock" to 1), deadLetters.countWaiting())
        assertEquals(newer.deadLetterId, deadLetters.findOldestWaiting("stock", "a")?.id)
        assertEquals(5, deadLettersLog.readAll().toList().size)
    }

    @Test
    fun `a dead letter saved twice, one that isn't there, or a change to an older version is refused`() = runBlocking {
        val deadLetters = StreamsDeadLetterRepository(node())
        val created = deadLettered(deadLetters, "stock", key = "a", minutesAfter = 1)
        val unknown = deadLettered(deadLetters, "stock", key = "b", minutesAfter = 2)
        deadLetters.save(created).unwrap()
        val replayed = DeadLetter.applyCreate(created).replayed(at).unwrap()
        deadLetters.save(replayed).unwrap()

        assertEquals(DeadLetterAlreadyExists(created.deadLetterId), deadLetters.save(created).getError())
        assertEquals(DeadLetterNotFound(unknown.deadLetterId), deadLetters.save(DeadLetter.applyCreate(unknown).replayed(at).unwrap()).getError())
        assertEquals(DeadLetterVersionConflict(created.deadLetterId, 1, 1), deadLetters.save(replayed).getError())
    }
}
