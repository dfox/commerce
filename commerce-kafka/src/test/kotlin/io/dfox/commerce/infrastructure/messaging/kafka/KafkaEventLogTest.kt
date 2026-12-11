package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.TestMessageAvro
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.EventLogContract
import io.dfox.commerce.infrastructure.messaging.TestMessage
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.take
import kotlinx.coroutines.flow.toList
import org.apache.kafka.clients.producer.ProducerRecord
import com.github.michaelbull.result.Ok
import io.dfox.commerce.infrastructure.messaging.LogPosition
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.mockk.mockk
import kotlin.test.assertNull
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlinx.coroutines.delay
import kotlin.concurrent.thread
import kotlinx.coroutines.withTimeout
import kotlin.uuid.Uuid

/** The log on a real broker, held to the contract every log must keep */
class KafkaEventLogTest : EventLogContract() {

    private val connection = KafkaTestBroker.connection

    private val topicName = "test-${Uuid.random()}"

    override fun log(retryDelay: Duration, maxRetryDelay: Duration, maxAttempts: Int): EventLog<TestMessage> =
        log(name = "test-${Uuid.random()}", retryDelay, maxRetryDelay, maxAttempts)

    private fun log(
        name: String,
        retryDelay: Duration = 1.seconds,
        maxRetryDelay: Duration = 4.seconds,
        maxAttempts: Int = 3,
        mapping: AvroMapping<TestMessage> = TestMessageAvro
    ): KafkaEventLog<TestMessage> {
        connection.createTopic(connection.topicName(name))
        return KafkaEventLog(
            TestMessage.spec(name),
            mapping,
            connection,
            retryDelay = retryDelay,
            maxRetryDelay = maxRetryDelay,
            maxAttempts = maxAttempts,
            clock = { time }
        )
    }

    /** Simulates a record that can't be written */
    private fun refusing(text: String) =
        object : AvroMapping<TestMessage> by TestMessageAvro {
            override fun toAvro(event: TestMessage) =
                if (event.text == text) throw IllegalStateException("Can't write $text") else TestMessageAvro.toAvro(event)
        }

    @Test
    fun `two nodes in one group handle every record once between them`() = runBlocking {
        // Each node has its own log on the topic, and so its own member of the group
        val nodes = listOf(log(topicName), log(topicName))
        val messages = ('a'..'h').map { key -> TestMessage(key.toString(), "text") }
        messages.forEach { nodes.first().publish(it) }
        val consumers = nodes.map { it.consumer("test") }

        // Each joins the group as it first polls, and the group shares the partitions out between them
        val handled = mutableListOf<String>()
        withTimeout(60.seconds) {
            while (handled.size < messages.size) {
                consumers.forEach { consumer ->
                    consumer.poll(max = 10, wait = 100.milliseconds).flatten().forEach { record ->
                        consumer.acknowledge(record)
                        handled.add(record.key)
                    }
                }
            }
        }

        assertEquals(messages.map { it.key }.sorted(), handled.sorted())
        nodes.forEach { it.close() }
    }

    @Test
    fun `a group that reads several topics reports each one's backlog on its own`() = runBlocking {
        val logs = listOf(log("test-${Uuid.random()}"), log("test-${Uuid.random()}"))
        val group = "group-${Uuid.random()}"
        logs.forEach { val _ = it.publish(TestMessage("a", "text")) }
        val consumers = logs.map { it.consumer(group) }

        // Each joins the group as it first polls, which is when it's given its partitions
        val read = mutableSetOf<String>()
        withTimeout(60.seconds) {
            while (read.size < logs.size) {
                consumers.zip(logs).forEach { (consumer, log) ->
                    if (consumer.poll(max = 10, wait = 100.milliseconds).flatten().isNotEmpty()) {
                        read.add(log.name)
                    }
                }
            }
        }

        val reported = connection.meters.find("commerce.consumer.backlog").tag("client", group).gauges()
            .mapNotNull { it.id.getTag("topic") }
        assertEquals(logs.map { it.name }.sorted(), reported.distinct().sorted())
        logs.forEach { it.close() }
    }

    @Test
    fun `closing a log while a read is under way lets the read finish first`() = runBlocking {
        val log = log(topicName)
        // More than the read's buffer holds, so it's still using the reader when closing starts
        val keys = (1..200).map { "key-$it" }
        keys.forEach { key -> val _ = log.publish(TestMessage(key, "text")) }

        // The read takes its first record, then closing starts on another thread while it holds the reader
        val read = mutableListOf<String>()
        val closed = CompletableDeferred<Unit>()
        log.readAll().collect { record ->
            read.add(record.key)
            if (read.size == 1) {
                val _ = thread { log.close(); closed.complete(Unit) }
                delay(200.milliseconds)
            }
        }
        withTimeout(10.seconds) { closed.await() }

        assertEquals(keys.sorted(), read.sorted())
    }

    @Test
    fun `closing a log while its group waits in a long poll doesn't wait for the poll`() = runBlocking {
        val log = log(topicName)
        val consumer = log.consumer("group-${Uuid.random()}")
        // A poll with nothing to read holds the consumer's thread for as long as it was asked to wait
        val polling = async(Dispatchers.IO) { runCatching { consumer.poll(max = 10, wait = 10.minutes) } }
        delay(500.milliseconds)

        val closed = CompletableDeferred<Unit>()
        val _ = thread { log.close(); closed.complete(Unit) }
        withTimeout(30.seconds) { closed.await() }

        // Woken, so it ends rather than waiting out its ten minutes
        val _ = withTimeout(30.seconds) { polling.await() }
    }

    @Test
    fun `a consumer asked for again on the same node is the same member of its group`() = runBlocking {
        val log = log(topicName)

        assertSame(log.consumer("test"), log.consumer("test"))
    }

    @Test
    fun `clients following at once share one follower and each gets every record`() = runBlocking {
        val log = log(topicName)
        log.publish(TestMessage("a", "a1"))
        log.publish(TestMessage("a", "a2"))
        val firstStarted = CompletableDeferred<Unit>()
        val secondStarted = CompletableDeferred<Unit>()

        assertSame(log.follow(recent = 1), log.follow(recent = 1))
        // Each takes the most recent, a2, and then a3, which is published once both have a2
        fun followed(started: CompletableDeferred<Unit>) = async {
            log.follow(recent = 1)
                .onEach { record -> if (record.event.unwrap().text == "a2") started.complete(Unit) }
                .take(2)
                .toList()
                .map { it.event.unwrap().text }
        }
        val first = followed(firstStarted)
        val second = followed(secondStarted)
        withTimeout(30.seconds) {
            firstStarted.await()
            secondStarted.await()
        }
        log.publish(TestMessage("a", "a3"))

        assertEquals(listOf("a2", "a3"), withTimeout(30.seconds) { first.await() })
        assertEquals(listOf("a2", "a3"), withTimeout(30.seconds) { second.await() })

        // Once nobody follows, the next client starts it again
        val again = withTimeout(30.seconds) {
            log.follow(recent = 1)
                .onEach { record -> if (record.event.unwrap().text == "a3") log.publish(TestMessage("a", "a4")) }
                .first { record -> record.event.unwrap().text == "a4" }
        }
        assertEquals("a4", again.event.unwrap().text)
    }

    @Test
    fun `an event that can't be written publishes nothing and the next one goes through`() = runBlocking {
        val orders = log(topicName, mapping = refusing("unwritable"))

        val _ = assertFailsWith<IllegalStateException> { orders.publish(TestMessage("a", "unwritable")) }
        orders.publish(TestMessage("a", "placed"))

        // A broker can take a moment to show what it has just confirmed
        val read = withTimeout(10.seconds) {
            var records = orders.readAll().toList()
            while (records.isEmpty()) {
                delay(50.milliseconds)
                records = orders.readAll().toList()
            }
            records
        }
        assertEquals(listOf("placed"), read.map { it.event.unwrap().text })
    }

    @Test
    fun `a record that isn't Avro arrives as a failure to decode`() = runBlocking {
        val log = log(topicName)

        connection.send(ProducerRecord(connection.topicName(topicName), "a", "Not Avro".toByteArray()))

        val reason = assertNotNull(log.readAll().toList().single().event.getError()).reason
        assertTrue(reason.startsWith("Can't be read"), reason)
    }

    @Test
    fun `a record that couldn't be read is read again by its position with the code running now`() = runBlocking {
        val before = log(topicName, mapping = unreadable)
        before.publish(TestMessage("a", "a1"))
        val position = before.readAll().toList().single().position

        // The same topic, read by a later version that knows how to read the record
        val after = log(topicName)

        assertNotNull(before.read(position)?.event?.getError())
        assertEquals(TestMessage("a", "a1"), after.read(position)?.event?.unwrap())
    }

    @Test
    fun `a record with no value arrives as an empty record`() = runBlocking {
        val log = log(topicName)

        connection.send(ProducerRecord<String, ByteArray>(connection.topicName(topicName), "a", null))

        assertEquals(EventDecodeFailed("Empty record"), log.readAll().toList().single().event.getError())
    }

    @Test
    fun `a position past the end of its partition has no record`() = runBlocking {
        val log = log(topicName)
        val position = log.publish(TestMessage("a", "a1")) as PartitionOffset

        assertNull(log.read(PartitionOffset(position.partition, position.offset + 100)))
    }

    @Test
    fun `a position from another kind of log is a bug`() = runBlocking {
        val log = log(topicName)
        val foreign = LogRecord(log.name, mockk<LogPosition>(), "a", Ok(TestMessage("a", "a1")), correlationId = null)

        val _ = assertFailsWith<IllegalArgumentException> { log.read(foreign.position) }
        val _ = assertFailsWith<IllegalStateException> { log.consumer("test").acknowledge(foreign) }
    }

    @Test
    fun `a consumer that holds no partitions yet passes over a record it's asked to try again`() = runBlocking {
        val log = log(topicName)
        val record = LogRecord(log.name, PartitionOffset(0, 0), "a", Ok(TestMessage("a", "a1")), correlationId = null)

        // It joins its group and is given partitions on its first poll
        assertNull(log.consumer("test").retryLater(record, "Refused"))
    }

    /** Simulates a reader that doesn't know a record's schema, as an older version wouldn't */
    private val unreadable =
        object : AvroMapping<TestMessage> by TestMessageAvro {
            override fun fromAvro(record: Any) = Err(EventDecodeFailed("Can't be read: unknown schema"))
        }
}
