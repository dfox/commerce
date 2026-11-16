package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.infrastructure.messaging.StreamClaims
import kotlinx.coroutines.runBlocking
import org.apache.kafka.clients.consumer.ConsumerRebalanceListener
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.errors.WakeupException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.toJavaDuration

/**
 * This node's membership of the group that hands out the partitions, on [topic], which has a
 * partition for each one of every other topic's. The partitions the group assigns this node are
 * the streams it owns. A Kafka consumer must poll to stay in its group, so it polls on a thread of
 * its own, and the group's rebalances run there.
 *
 * A stream is owned only once it has been claimed in [claims] and a claim marker written to every
 * log by [mark], which fences off the previous owner, so a save is never made without fencing.
 */
internal class KafkaOwnership(
    private val connection: KafkaConnection,
    private val topic: String,
    private val claims: StreamClaims,
    private val mark: suspend (stream: String, epoch: Long) -> Unit
) : Ownership, AutoCloseable {

    // Each owned stream, with the epoch this node claimed it with. Saves, runs and polls ask for it
    // all the time, and copying a map each time showed in a profile, so the group's thread, the
    // only one that changes it, replaces it whole, and everyone else reads it as it is.
    @Volatile
    private var owned: Map<String, Long> = emptyMap()

    private val assigned = CountDownLatch(1)

    @Volatile
    private var running = true

    private val consumer = connection.ownershipConsumer()

    private val listener = object : ConsumerRebalanceListener {
        override fun onPartitionsAssigned(partitions: Collection<TopicPartition>) {
            partitions.forEach { partition ->
                val stream = PartitionOffset.streamOf(partition.partition())
                val epoch = runBlocking {
                    val epoch = claims.claim(stream)
                    mark(stream, epoch)
                    epoch
                }
                owned = owned + (stream to epoch)
            }
            assigned.countDown()
        }

        override fun onPartitionsRevoked(partitions: Collection<TopicPartition>) {
            owned = owned - partitions.map { PartitionOffset.streamOf(it.partition()) }.toSet()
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
                } catch (_: Exception) {
                    rejoin()
                }
            }
        }
    }

    /**
     * Leaves the group and joins it again, after a pause, so that it assigns this node's partitions
     * afresh. That's what a rebalance that threw needs, such as one whose claim failed because the
     * store was unreachable: the partitions it was assigning stay assigned to this node, but aren't
     * owned, and nothing would claim them again. Kafka's client logs what the listener threw.
     */
    private fun rejoin() {
        consumer.unsubscribe()
        Thread.sleep(REJOIN_PAUSE.inWholeMilliseconds)
        consumer.subscribe(listOf(topic), listener)
    }

    override fun owned(): Map<String, Long> = owned

    override suspend fun holds(stream: String, epoch: Long): Boolean = claims.latest(stream) == epoch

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
        val REJOIN_PAUSE = 1.seconds
    }
}
