package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.Sweeper
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.WakeupException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.toJavaDuration

/**
 * This node's membership of the group that picks the sweeper, on a topic with one partition. The
 * group assigns it to one node, which sweeps, and if that node goes, Kafka assigns it to another. A
 * Kafka consumer must poll to stay in its group, so it polls on a thread of its own, and the
 * group's rebalances run there.
 *
 * @param connection the broker
 * @param topic the topic, of one partition, whose partition the group assigns
 */
internal class KafkaSweeper(connection: KafkaConnection, private val topic: String) : Sweeper, AutoCloseable {

    @Volatile
    private var sweeps = false

    private val assigned = CountDownLatch(1)

    @Volatile
    private var running = true

    private val consumer = connection.groupMemberConsumer(KafkaConnection.SWEEPER)

    private val listener = object : ConsumerRebalanceListener {
        override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) {
            if (partitions.isNotEmpty()) {
                sweeps = true
            }
            assigned.countDown()
        }

        override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {
            if (partitions.isNotEmpty()) {
                sweeps = false
            }
        }

        // Another node may already sweep, so it's let go of as if revoked
        override fun onPartitionsLost(partitions: Collection<TopicPartition>) = onPartitionsRevoked(partitions)
    }

    private val polling = thread(name = "commerce-sweeper", isDaemon = true) {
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

    /** Says whether the group has assigned this node the topic's partition */
    override fun sweepsHere(): Boolean = sweeps

    /**
     * Returns once the group has first said whether this node sweeps.
     *
     * @param timeout how long to wait
     * @throws IllegalStateException if it hasn't said within [timeout], such as when the broker is
     * unreachable
     */
    fun awaitAssignment(timeout: Duration) {
        if (!assigned.await(timeout.inWholeMilliseconds, TimeUnit.MILLISECONDS)) {
            throw IllegalStateException("The sweeper group said nothing within $timeout")
        }
    }

    /** Leaves the group, which hands the sweeping to another node */
    override fun close() {
        running = false
        consumer.wakeup()
        polling.join()
    }

    private companion object {
        /** How long each poll waits, which is how long leaving can take */
        val POLL = 500.milliseconds
    }
}
