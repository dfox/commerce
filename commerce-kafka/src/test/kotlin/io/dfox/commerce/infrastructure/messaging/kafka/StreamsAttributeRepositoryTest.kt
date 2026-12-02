package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.attribute.AttributeRenamed
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.attribute.AttributeVersionConflict
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute.StreamsAttributeRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** Attributes saved as commands through Kafka Streams, on a real broker, as each node runs them */
class StreamsAttributeRepositoryTest {

    private val logs = TestLogs()
    // The attributes' topic is still where they're saved, so it's made first, as KafkaTopics makes it
    private val attributesLog = logs.log(TopicSpecs.attributes)
    private val nodes = mutableListOf<StreamsAggregates>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    @AfterTest
    fun close() {
        scope.cancel()
        nodes.forEach { it.close() }
        logs.close()
    }

    /** A node's attributes, started, with stores of its own */
    private suspend fun node(): AttributeRepository =
        StreamsAggregates(logs.config, createTempDirectory("aggregates-test"), waitLimit = 1.minutes)
            .also { aggregates ->
                nodes.add(aggregates)
                aggregates.start(scope)
            }
            .let(::StreamsAttributeRepository)

    private fun created(id: AttributeId = AttributeId.random(), name: String = "Color", createdAt: Instant = at): AttributeCreated =
        Attribute.create(id, mapOf("en" to name), createdAt).unwrap()

    private fun renamed(created: AttributeCreated, name: String): AttributeRenamed =
        checkNotNull(Attribute.applyCreate(created).rename(mapOf("en" to name), at).unwrap())

    @Test
    fun `a saved attribute can be read straight away and its event is in its topic`() = runBlocking {
        val attributes = node()
        val created = created()
        val renamed = renamed(created, "Colour")

        attributes.save(created).unwrap()
        attributes.save(renamed).unwrap()

        val attribute = assertNotNull(attributes.findById(created.attributeId))
        assertEquals(1, attribute.version)
        assertEquals("Colour", attribute.names.nameFor(emptyList()))
        // The test's topics are its own, so these are the only events in them
        assertEquals(listOf(created, renamed), attributesLog.readAll().toList().map { it.event.unwrap() })
    }

    @Test
    fun `a consumer of the topic acknowledges every event though each transaction leaves a marker`() = runBlocking {
        val attributes = node()
        val created = created()
        attributes.save(created).unwrap()
        attributes.save(renamed(created, "Colour")).unwrap()
        val consumer = attributesLog.consumer("reader")

        val read = mutableListOf<Any>()
        eventually {
            consumer.poll(max = 10, wait = 1.seconds).flatten().forEach { record ->
                consumer.acknowledge(record)
                read.add(record.event.unwrap())
            }
            read.size == 2
        }

        // The last transaction's marker is passed over by the next poll, as a claim marker is
        assertEquals(emptyList(), consumer.poll(max = 10, wait = 1.seconds).flatten())
        assertEquals(0, consumer.progress().backlog)
    }

    @Test
    fun `a save that doesn't follow on is refused as the repository would refuse it`() = runBlocking {
        val attributes = node()
        val created = created()
        attributes.save(created).unwrap()
        attributes.save(renamed(created, "Colour")).unwrap()

        assertEquals(AttributeAlreadyExists(created.attributeId), attributes.save(created).getError())
        assertEquals(AttributeVersionConflict(created.attributeId, 1, 1), attributes.save(renamed(created, "Hue")).getError())
        val unknown = created()
        assertEquals(AttributeNotFound(unknown.attributeId), attributes.save(renamed(unknown, "Size")).getError())
    }

    @Test
    fun `lists the attributes oldest first a page at a time`() = runBlocking {
        val attributes = node()
        val first = created(name = "Size", createdAt = at)
        val second = created(name = "Color", createdAt = at + 1.seconds)
        val third = created(name = "Material", createdAt = at + 2.seconds)
        listOf(third, first, second).forEach { attributes.save(it).unwrap() }

        val page = attributes.findPage(after = null, size = 2)
        val rest = attributes.findPage(page.next, size = 2)

        assertEquals(listOf(first.attributeId, second.attributeId), page.items.map { it.id })
        assertEquals(listOf(third.attributeId), rest.items.map { it.id })
        assertEquals(null, rest.next)
    }

    @Test
    fun `another node reads what one saved and can change it`() = runBlocking {
        val first = node()
        val second = node()
        val created = created()

        first.save(created).unwrap()
        eventually { second.findById(created.attributeId) != null }
        second.save(renamed(created, "Colour")).unwrap()

        eventually { first.findById(created.attributeId)?.version == 1 }
    }

    /** Waits until [check] holds, since another node's copy catches up a moment after a save */
    private suspend fun eventually(check: suspend () -> Boolean) =
        withTimeout(1.minutes) {
            while (!check()) {
                delay(50.milliseconds)
            }
        }
}
