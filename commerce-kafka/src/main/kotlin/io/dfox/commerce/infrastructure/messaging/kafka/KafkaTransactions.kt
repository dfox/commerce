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

/**
 * Publishes to several topics in one Kafka transaction, which consumers reading only committed
 * records see all of or none of. There's one transactional producer, so transactions take turns,
 * which suits their only use: an aggregate's change that other contexts must hear of with it.
 */
internal class KafkaTransactions(private val connection: KafkaConnection) : LogTransactions, AutoCloseable {

    private val lock = Mutex()

    // Made when first needed, and made again after a failure leaves it unable to go on
    private var producer: KafkaProducer<String, ByteArray>? = null

    /**
     * Each record is written inside the transaction, so a record that can't be written aborts it
     * too. Committing waits for every record, so each one's position is known once it's done.
     */
    override suspend fun publishTogether(change: AggregateChange): List<LogPosition> =
        lock.withLock {
            withContext(Dispatchers.IO) {
                val producer = producer ?: connection.transactionalProducer().also { producer = it }
                try {
                    producer.beginTransaction()
                    val sent = change.publications.map { publication -> producer.send(publication.toRecord()) }
                    producer.commitTransaction()
                    sent.map { future -> future.get().let { PartitionOffset(it.partition(), it.offset()) } }
                } catch (e: Exception) {
                    abandon(producer)
                    throw e
                }
            }
        }

    /**
     * Aborts the transaction, so none of it is seen. A producer that can't abort, such as one a
     * second copy of the application has fenced off, is closed, and the next transaction makes
     * another.
     */
    private fun abandon(producer: KafkaProducer<String, ByteArray>) {
        try {
            producer.abortTransaction()
        } catch (_: Exception) {
            producer.close()
            this.producer = null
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
        producer?.close()
    }
}
