package io.dfox.commerce.infrastructure.messaging.kafka

import kotlinx.coroutines.runBlocking
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.errors.InvalidTopicException
import org.apache.kafka.common.errors.RecordTooLargeException
import org.apache.kafka.common.errors.UnknownTopicOrPartitionException
import java.util.concurrent.ExecutionException
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

/** What the connection does when the broker refuses it, on a real broker */
class KafkaConnectionTest {

    private val connection = KafkaTestBroker.connection

    @Test
    fun `a topic the broker won't make for any reason but its being there fails`() {
        val error = assertFailsWith<ExecutionException> { connection.createTopic("not a topic name!") }

        assertIs<InvalidTopicException>(error.cause)
    }

    @Test
    fun `a topic that never shows fails once the wait is over`() {
        val error = assertFailsWith<ExecutionException> { connection.partitionsOf("missing-${Uuid.random()}", timeout = 200.milliseconds) }

        assertIs<UnknownTopicOrPartitionException>(error.cause)
    }

    @Test
    fun `a record the broker refuses fails the send`() = runBlocking {
        val topic = connection.topicName("test-${Uuid.random()}")
        connection.createTopic(topic)

        // Larger than a producer sends by default
        val _ = assertFailsWith<RecordTooLargeException> { connection.send(ProducerRecord(topic, "a", ByteArray(2_000_000))) }
    }

    @Test
    fun `a sweeper the group hasn't placed yet fails its wait`() {
        KafkaSweeper(connection, connection.topicName("sweeper-${Uuid.random()}")).use { sweeper ->
            // Far shorter than joining a group takes
            val _ = assertFailsWith<IllegalStateException> { sweeper.awaitAssignment(1.milliseconds) }
        }
    }
}
