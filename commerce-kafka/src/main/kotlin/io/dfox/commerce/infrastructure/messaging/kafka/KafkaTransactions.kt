package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.AggregateChange
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogTransactions
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.infrastructure.messaging.Publication
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerRecord
import java.util.concurrent.ConcurrentHashMap

/**
 * Publishes each aggregate's change in a Kafka transaction. Each stream a node owns has a
 * transactional producer of its own, whose ID is the stream's, so the stream's next owner fences
 * this one's off. Changes in different streams don't wait for each other, and changes in one take
 * turns.
 */
internal class KafkaTransactions(private val connection: KafkaConnection) : LogTransactions, AutoCloseable {

    /** One stream's producer, made when first needed, and made again after a failure leaves it unable to go on */
    private class Writer {
        val lock = Mutex()

        // Only changed holding the lock
        @Volatile
        var producer: KafkaProducer<String, ByteArray>? = null
    }

    private val writers = ConcurrentHashMap<String, Writer>()

    /**
     * The record is written inside the transaction, so one that can't be written aborts it too.
     * Committing waits for the record, so its position is known once it's done.
     */
    override suspend fun publish(change: AggregateChange): LogPosition {
        val writer = writers.computeIfAbsent(change.stream) { Writer() }
        return writer.lock.withLock {
            withContext(Dispatchers.IO) {
                val producer = writer.producer ?: connection.transactionalProducer(change.stream).also { writer.producer = it }
                try {
                    producer.beginTransaction()
                    val sent = producer.send(change.publication.toRecord())
                    producer.commitTransaction()
                    sent.get().let { PartitionOffset(it.partition(), it.offset()) }
                } catch (e: Exception) {
                    abandon(writer, producer)
                    throw e
                }
            }
        }
    }

    /**
     * Starts [stream]'s producer as soon as this node owns it, which fences off the previous
     * owner's at once, rather than at this node's first change
     */
    suspend fun takeOver(stream: String) {
        val writer = writers.computeIfAbsent(stream) { Writer() }
        writer.lock.withLock {
            if (writer.producer == null) {
                writer.producer = withContext(Dispatchers.IO) { connection.transactionalProducer(stream) }
            }
        }
    }

    /** Closes [stream]'s producer, which another node now owns, once any change it's making is done */
    suspend fun release(stream: String) {
        val writer = writers.remove(stream) ?: return
        writer.lock.withLock {
            writer.producer?.close()
            writer.producer = null
        }
    }

    /**
     * Aborts the transaction, so none of it is seen. A producer that can't abort, such as one the
     * stream's next owner has fenced off, is closed, and the next transaction makes another.
     */
    private fun abandon(writer: Writer, producer: KafkaProducer<String, ByteArray>) {
        try {
            producer.abortTransaction()
        } catch (_: Exception) {
            producer.close()
            writer.producer = null
        }
    }

    private fun <E : Any> Publication<E>.toRecord(): ProducerRecord<String, ByteArray> {
        val log = log
        if (log !is KafkaEventLog) {
            throw IllegalArgumentException("${log.name} isn't on Kafka, so it can't join a Kafka transaction")
        }
        return log.recordOf(event)
    }

    override fun close() {
        writers.values.forEach { it.producer?.close() }
    }
}
