package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import kotlinx.coroutines.runBlocking
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.WakeupException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.toJavaDuration

/**
 * This node's membership of the group that hands out the partitions, on [topic], which has a
 * partition for each one of every other topic's. The partitions the group assigns this node are
 * the streams it owns. A Kafka consumer must poll to stay in its group, so it polls on a thread of
 * its own, and the group's rebalances run there.
 *
 * A stream is owned only once its producer has started, which fences off the previous owner's, and
 * stops being owned before its producer is closed, so a save is never made without fencing.
 */
internal class KafkaOwnership(
    private val connection: KafkaConnection,
    private val transactions: KafkaTransactions,
    private val topic: String
) : Ownership, AutoCloseable {

    // Each owned stream, with the group's generation when it was assigned, which only goes up
    private val owned = ConcurrentHashMap<String, Long>()

    private val assigned = CountDownLatch(1)

    @Volatile
    private var running = true

    private val consumer = connection.ownershipConsumer()

    private val listener = object : ConsumerRebalanceListener {
        override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) {
            val generation = consumer.groupMetadata().generationId().toLong()
            partitions.forEach { partition ->
                val stream = PartitionOffset.streamOf(partition.partition())
                runBlocking { transactions.takeOver(stream) }
                owned[stream] = generation
            }
            assigned.countDown()
        }

        override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {
            partitions.forEach { partition ->
                val stream = PartitionOffset.streamOf(partition.partition())
                val _ = owned.remove(stream)
                runBlocking { transactions.release(stream) }
            }
        }

        // Another node may already own them, so they're let go of as if revoked
        override fun onPartitionsLost(partitions: Collection<TopicPartition>) = onPartitionsRevoked(partitions)
    }

    private val polling = thread(name = "commerce-ownership", isDaemon = true) {
        consumer.use {
            consumer.subscribe(listOf(topic), listener)
            while (running) {
                try {
                    val _ = consumer.poll(POLL.toJavaDuration())
                } catch (e: WakeupException) {
                    if (running) {
                        throw e
                    }
                }
            }
        }
    }

    override fun owned(): Map<String, Long> = owned.toMap()

    /**
     * Returns once the group has assigned this node its first partitions, if any
     *
     * @throws IllegalStateException if it hasn't within [timeout], such as when the broker is unreachable
     */
    fun awaitAssignment(timeout: Duration) {
        if (!assigned.await(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)) {
            throw IllegalStateException("The ownership group assigned no partitions within $timeout")
        }
    }

    /** Leaves the group, which hands this node's partitions to the others */
    override fun close() {
        running = false
        consumer.wakeup()
        polling.join()
    }

    private companion object {
        val POLL = 500.milliseconds
    }
}
