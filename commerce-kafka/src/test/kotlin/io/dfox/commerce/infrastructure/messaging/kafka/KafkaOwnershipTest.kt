package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.avro.TestMessageAvro
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.TestMessage
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.uuid.Uuid

/** How nodes share the partitions, and how a node that lost one is kept from writing to it */
class KafkaOwnershipTest {

    private val config = KafkaTestBroker.config()

    private val every = (0 until config.partitions).map { "p$it" }.toSet()

    private val open = mutableListOf<KafkaTopics>()

    /** A node, which has joined the group once this returns */
    private fun node(): KafkaTopics = KafkaTopics.open(config, reset = false).also { open.add(it) }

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
    fun testANodeThatLostAStreamCanNoLongerSaveInIt() = runBlocking {
        val connection = KafkaTestBroker.connection
        val name = "test-${Uuid.random()}"
        connection.createTopic(connection.topicName(name))
        val log = KafkaEventLog(TestMessage.spec(name), TestMessageAvro, connection)
        val stale = KafkaTransactions(connection)
        val current = KafkaTransactions(connection)
        val message = TestMessage("a", "a1")
        val stream = log.streamOf(message)
        stale.takeOver(stream)
        AggregateLog(log, stale).record(message)

        // Another node takes the stream over, as if this one had been paused while it moved
        current.takeOver(stream)

        val _ = assertFails { AggregateLog(log, stale).record(TestMessage("a", "a2")) }
        AggregateLog(log, current).record(TestMessage("a", "a3"))
        stale.close()
        current.close()
    }
}
