package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.avro.TestMessageAvro
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.CountingClaims
import io.dfox.commerce.infrastructure.messaging.StreamClaims
import io.dfox.commerce.infrastructure.messaging.TestMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** How nodes share the partitions, and how a node that lost one is kept from writing to it */
class KafkaOwnershipTest {

    private val config = KafkaTestBroker.config()

    private val every = (0 until config.partitions).map { "p$it" }.toSet()

    private val open = mutableListOf<KafkaTopics>()

    // Shared by every node, as the store is
    private val claims = CountingClaims()

    /** A node, which has joined the group once this returns */
    private fun node(): KafkaTopics = KafkaTopics.open(config, reset = false, claims).also { open.add(it) }

    private fun KafkaTopics.streams(): Set<String> = ownership.owned()?.keys.orEmpty()

    @AfterTest
    fun closeNodes() = open.forEach { it.close() }

    /** Waits for the group to settle as [settled] expects, since a rebalance takes a moment */
    private suspend fun awaitGroup(settled: () -> Boolean) =
        withTimeout(60.seconds) {
            while (!settled()) {
                delay(100.milliseconds)
            }
        }

    @Test
    fun testANodeOnItsOwnOwnsEveryPartition() {
        assertEquals(every, node().streams())
    }

    /** Simulates the store being unreachable for the first claim, as when Redis restarts */
    private class FirstClaimFails(private val delegate: StreamClaims) : StreamClaims by delegate {
        private val failed = AtomicBoolean(false)

        override suspend fun claim(stream: String): Long {
            if (failed.compareAndSet(false, true)) {
                throw IllegalStateException("The store is unreachable")
            }
            return delegate.claim(stream)
        }
    }

    @Test
    fun testANodeWhoseClaimFailsJoinsAgainAndOwnsEveryPartition() {
        val node = KafkaTopics.open(config, reset = false, FirstClaimFails(claims)).also { open.add(it) }

        assertEquals(every, node.streams())
    }

    @Test
    fun testNodesShareThePartitionsAndOneThatLeavesHandsItsOnToTheOthers() = runBlocking {
        val first = node()
        val second = node()

        awaitGroup { first.streams().isNotEmpty() && second.streams().isNotEmpty() && first.streams() + second.streams() == every }
        assertEquals(emptySet(), first.streams() intersect second.streams())

        first.close()
        open.remove(first)

        awaitGroup { second.streams() == every }
    }

    @Test
    fun testANodeClaimsEachPartitionItTakesOverInEveryTopic() = runBlocking {
        val node = node()

        val stream = node.carts.streams().first()
        val epoch = assertNotNull(node.ownership.owned()?.get(stream))
        assertEquals(epoch, claims.latest(stream))
        assertTrue(node.ownership.holds(stream, epoch))
    }

    @Test
    fun testANodeThatLostAStreamCanNoLongerSaveInItAndWhatItWritesIsLeftOut() = runBlocking {
        val node = node()
        val connection = KafkaTestBroker.connection
        val name = "test-${Uuid.random()}"
        connection.createTopic(connection.topicName(name))
        val log = KafkaEventLog(TestMessage.spec(name), TestMessageAvro, connection)
        val stream = log.streamOf(TestMessage("a", "a1"))
        val aggregate = AggregateLog(log, node.ownership)
        aggregate.record(TestMessage("a", "a1"))

        // Another node takes the stream over, as if this one had been paused while it moved
        val next = claims.claim(stream)
        log.claim(stream, next)

        val _ = assertFails { aggregate.record(TestMessage("a", "a2")) }
        log.publish(TestMessage("a", "a3"), next)
        assertEquals(listOf("a1", "a3"), log.readAll().toList().map { it.event.unwrap().text })
    }
}
