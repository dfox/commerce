package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.reporting.ProductSalesTopology
import io.dfox.commerce.infrastructure.messaging.kafka.reporting.ReportKeys
import io.dfox.commerce.infrastructure.messaging.kafka.reporting.ReportReads
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.service.reporting.SalesSummary
import io.dfox.commerce.service.reporting.SoldProduct
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import io.dfox.commerce.infrastructure.keepRunning
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.apache.kafka.clients.admin.Admin
import org.apache.kafka.clients.admin.AdminClientConfig
import org.apache.kafka.clients.admin.NewTopic
import org.apache.kafka.clients.consumer.ConsumerConfig
import org.apache.kafka.clients.consumer.KafkaConsumer
import org.apache.kafka.clients.producer.KafkaProducer
import org.apache.kafka.clients.producer.ProducerConfig
import org.apache.kafka.clients.producer.ProducerRecord
import org.apache.kafka.common.TopicPartition
import org.apache.kafka.common.config.TopicConfig
import org.apache.kafka.common.errors.TopicExistsException
import org.apache.kafka.common.serialization.ByteArrayDeserializer
import org.apache.kafka.common.serialization.ByteArraySerializer
import org.apache.kafka.common.serialization.StringDeserializer
import org.apache.kafka.common.serialization.StringSerializer
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.Tags
import io.micrometer.core.instrument.binder.kafka.KafkaStreamsMetrics
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import org.apache.kafka.streams.KafkaStreams
import org.apache.kafka.streams.StoreQueryParameters
import org.apache.kafka.streams.StreamsConfig
import org.apache.kafka.streams.state.QueryableStoreTypes
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore
import java.nio.file.Path
import java.time.Duration as JavaDuration
import java.util.Properties
import java.util.concurrent.ExecutionException
import java.util.concurrent.atomic.AtomicReference
import kotlin.io.path.createTempDirectory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The sales report on Kafka Streams.
 * [ProductSalesTopology][io.dfox.commerce.infrastructure.messaging.kafka.reporting.ProductSalesTopology]
 * does the counting. This runs it, and answers reads from the report it writes, which every node
 * keeps a copy of.
 *
 * A rebuild runs the topology again under a new application ID, a generation, which reads sales'
 * log from the start into a report of its own, beside the one being read. Once its report has got
 * as far through every partition as the log had when it began, it's marked ready, this node reads
 * it instead, and the generation is recorded in a topic of its own. Every node follows that topic
 * and moves to the new generation once its copy is ready. Streams keeps each generation's place,
 * its state and its fencing. The topics of a generation that's been replaced are left for
 * `reset.sh`.
 *
 * Each node runs every generation it reads, and the nodes share each generation's work as Streams
 * assigns it.
 *
 * @param config where the broker is, and how topics are named and made
 * @param stateDirectory where each generation keeps its stores on this node
 * @param waitLimit how long a rebuild waits to catch up, and a generation to start
 * @param meters where each generation's Streams metrics go, such as how far it is behind sales'
 * log, labelled `client=sales-report`, which records nothing unless a node hands in a registry
 */
class StreamsProductSalesReport(
    private val config: KafkaConfig,
    private val stateDirectory: Path = createTempDirectory("commerce-product-sales"),
    private val waitLimit: Duration = 5.minutes,
    private val meters: MeterRegistry = CompositeMeterRegistry()
) : ProductSalesReport, AutoCloseable {

    private val admin = Admin.create(mapOf(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers))

    private val producer = KafkaProducer(
        mapOf(
            ProducerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
            ProducerConfig.ACKS_CONFIG to "all"
        ),
        StringSerializer(),
        ByteArraySerializer()
    )

    private val salesTopic = config.prefix + TopicSpecs.sales.name

    private val generationTopic = config.prefix + GENERATION_TOPIC

    private val current = AtomicReference<Generation?>(null)

    /**
     * Held while moving to another generation, by a rebuild here or one followed from another node,
     * so one moves at a time.
     */
    private val moving = Mutex()

    /** One run of the topology, with its own application ID and report, and its metrics */
    private class Generation(val number: Int, val streams: KafkaStreams, private val metrics: KafkaStreamsMetrics) {
        /**
         * Reads this node's copy of the generation's report, allowing stale reads, so a node reads
         * its copy even while Streams moves tasks between nodes.
         *
         * @return the copy
         */
        fun report(): ReadOnlyKeyValueStore<String, ByteArray> =
            streams.store(
                StoreQueryParameters.fromNameAndType(ProductSalesTopology.REPORT_STORE, QueryableStoreTypes.keyValueStore<String, ByteArray>())
                    .enableStaleStores()
            )

        /** Stops the generation on this node */
        fun close() {
            metrics.close()
            val _ = streams.close(CLOSE_WAIT)
        }
    }

    /**
     * Starts the generation the nodes read now, waiting until it runs, and follows the generation topic
     * for one a rebuild makes on another node.
     *
     * @param scope the scope it follows in
     * @return the job that follows the generation topic
     */
    suspend fun start(scope: CoroutineScope): Job {
        withContext(Dispatchers.IO) { createTopic(generationTopic) }
        val number = latestGeneration() ?: 0
        current.set(open(number, ready = number > 0))
        return scope.launch {
            // Nothing here can report a failure, but a node that stopped following would serve an
            // old generation's totals for good, so it tries again on the next turn
            keepRunning(pause = FOLLOW_EVERY, report = {}) {
                delay(FOLLOW_EVERY)
                follow()
            }
        }
    }

    /** Reads a page of the best sellers from this node's copy of the current generation's report */
    override suspend fun findPage(after: ProductSalesCursor?, size: Int): Page<SoldProduct, ProductSalesCursor> =
        withContext(Dispatchers.IO) { ReportReads.findPage(generation().report(), after, size) }

    /** Reads the orders and revenue from this node's copy of the current generation's report */
    override suspend fun findSummary(): SalesSummary = withContext(Dispatchers.IO) { summaryOf(generation()) }

    /**
     * Counts sales' log again from the start in a new generation, and moves every node to it once it
     * has caught up
     */
    override suspend fun rebuild(): SalesSummary {
        moving.withLock {
            val number = generation().number + 1
            val lasts = withContext(Dispatchers.IO) { lastRecordsOf(salesTopic) }
            val next = open(number, ready = false)
            // A generation left running would hold its state directory, which trying again needs
            closingOnFailure(next) {
                awaitCaughtUp(next, lasts)
                withContext(Dispatchers.IO) {
                    val _ = producer.send(ProducerRecord(reportTopicOf(number), ReportKeys.READY, number.toString().toByteArray())).get()
                }
                awaitReady(next)
                withContext(Dispatchers.IO) {
                    val _ = producer.send(ProducerRecord(generationTopic, CURRENT, number.toString().toByteArray())).get()
                }
            }
            moveTo(next)
        }
        return findSummary()
    }

    /**
     * Reads the revenue now and then, since most events change none, and passes it on only when it
     * changes
     */
    override fun followRevenue(): Flow<Money> =
        flow {
            while (true) {
                emit(findSummary().revenue)
                delay(REVENUE_REFRESH)
            }
        }.distinctUntilChanged()

    /** Moves to the generation another node rebuilt, if there's a newer one, once this node's copy of it is ready */
    private suspend fun follow() {
        val latest = latestGeneration() ?: return
        if (latest <= generation().number) {
            return
        }
        moving.withLock {
            if (latest > generation().number) {
                moveTo(open(latest, ready = true))
            }
        }
    }

    /** Reads [next] instead, and stops the generation read before */
    private fun moveTo(next: Generation) {
        current.getAndSet(next)?.close()
    }

    /** The generation this node reads */
    private fun generation(): Generation = current.get() ?: throw IllegalStateException("The sales report hasn't started")

    /** The generation this node reads, which tests watch for a rebuild */
    internal val generationNumber: Int
        get() = generation().number

    /** Starts generation [number], once it's running, and once its report is marked [ready] if it must be */
    private suspend fun open(number: Int, ready: Boolean): Generation {
        val generation = withContext(Dispatchers.IO) {
            createTopic(reportTopicOf(number))
            val streams = KafkaStreams(ProductSalesTopology.build(salesTopic, reportTopicOf(number)), propertiesOf(number))
            streams.start()
            Generation(number, streams, KafkaStreamsMetrics(streams, Tags.of(CLIENT_TAG, "sales-report")).also { it.bindTo(meters) })
        }
        closingOnFailure(generation) {
            await("generation $number to run") {
                when (generation.streams.state()) {
                    KafkaStreams.State.RUNNING -> true
                    KafkaStreams.State.ERROR, KafkaStreams.State.NOT_RUNNING ->
                        throw IllegalStateException("The sales report's generation $number stopped")
                    else -> false
                }
            }
            if (ready) {
                awaitReady(generation)
            }
        }
        return generation
    }

    /** Runs [block], and stops [generation] on this node if it throws */
    private suspend fun closingOnFailure(generation: Generation, block: suspend () -> Unit) {
        try {
            block()
        } catch (e: Throwable) {
            withContext(NonCancellable + Dispatchers.IO) { generation.close() }
            throw e
        }
    }

    /** Waits until [generation]'s report has counted the record at each of [lasts], by partition */
    private suspend fun awaitCaughtUp(generation: Generation, lasts: Map<Int, Long>) =
        await("generation ${generation.number} to catch up") {
            val report = generation.report()
            lasts.all { (partition, last) ->
                (report.get(ReportKeys.positionOf(partition))?.let { String(it).toLong() } ?: -1) >= last
            }
        }

    /** Waits until [generation]'s report holds the mark that its rebuild caught up */
    private suspend fun awaitReady(generation: Generation) =
        await("generation ${generation.number} to be ready") { generation.report().get(ReportKeys.READY) != null }

    /** Waits until [done], which can block, checking again every [CHECK_EVERY] */
    private suspend fun await(what: String, done: () -> Boolean) {
        val deadline = System.nanoTime() + waitLimit.inWholeNanoseconds
        while (!withContext(Dispatchers.IO) { runCatching(done).getOrDefault(false) }) {
            if (System.nanoTime() > deadline) {
                throw IllegalStateException("Waited $waitLimit for $what")
            }
            delay(CHECK_EVERY)
        }
    }

    /** What the sales have come to, as [generation] counts them */
    private fun summaryOf(generation: Generation): SalesSummary = ReportReads.summaryOf(generation.report())

    /** The generation the nodes read, as the last rebuild recorded it, or null if there's been none */
    private suspend fun latestGeneration(): Int? =
        withContext(Dispatchers.IO) {
            KafkaConsumer(
                mapOf(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers),
                StringDeserializer(),
                ByteArrayDeserializer()
            ).use { consumer ->
                val partition = TopicPartition(generationTopic, 0)
                consumer.assign(listOf(partition))
                consumer.seekToEnd(listOf(partition))
                val end = consumer.position(partition)
                if (end == 0L) {
                    null
                }
                else {
                    consumer.seek(partition, end - 1)
                    consumer.poll(POLL_WAIT).records(partition).lastOrNull()?.value()?.let { String(it).toInt() }
                }
            }
        }

    /**
     * Each partition of [topic] that holds a committed record, with the offset of its last one.
     * Sales are written in transactions, and a partition's last offset is then the marker that
     * commits one, which no reader sees, so the last record is found by reading back from the end.
     */
    private fun lastRecordsOf(topic: String): Map<Int, Long> =
        KafkaConsumer(
            mapOf(
                ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                ConsumerConfig.ISOLATION_LEVEL_CONFIG to "read_committed",
                ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG to false
            ),
            ByteArrayDeserializer(),
            ByteArrayDeserializer()
        ).use { consumer ->
            consumer.partitionsFor(topic).mapNotNull { info ->
                val partition = TopicPartition(topic, info.partition())
                lastRecordIn(consumer, partition)?.let { last -> info.partition() to last }
            }.toMap()
        }

    /**
     * The offset of the last committed record in [partition], or null if it has none. It reads from
     * a little before the end, and from twice as far back each time it finds nothing, since what
     * follows the last record is usually just a marker.
     */
    private fun lastRecordIn(consumer: KafkaConsumer<ByteArray, ByteArray>, partition: TopicPartition): Long? {
        consumer.assign(listOf(partition))
        val start = consumer.beginningOffsets(listOf(partition)).getValue(partition)
        consumer.seekToEnd(listOf(partition))
        val end = consumer.position(partition)
        val deadline = System.nanoTime() + waitLimit.inWholeNanoseconds
        var span = LOOK_BACK
        var from = end
        while (from > start) {
            from = maxOf(start, end - span)
            consumer.seek(partition, from)
            var last: Long? = null
            while (consumer.position(partition) < end) {
                if (System.nanoTime() > deadline) {
                    throw IllegalStateException("Waited $waitLimit to read the end of $partition")
                }
                consumer.poll(POLL_WAIT).records(partition).lastOrNull()?.let { record -> last = record.offset() }
            }
            if (last != null) {
                return last
            }
            span *= 2
        }
        return null
    }

    /**
     * Makes [topic], of one partition that keeps only each key's latest value, unless it's there,
     * and waits until a consumer can see it, since Streams reads a global table's partitions that
     * way as it starts, and a topic just made can take a moment to show
     */
    private fun createTopic(topic: String) {
        val newTopic = NewTopic(topic, 1, config.replicationFactor)
            .configs(mapOf(TopicConfig.CLEANUP_POLICY_CONFIG to TopicConfig.CLEANUP_POLICY_COMPACT))
        try {
            admin.createTopics(listOf(newTopic)).all().get()
        } catch (e: ExecutionException) {
            if (e.cause !is TopicExistsException) {
                throw e
            }
        }
        KafkaConsumer(
            mapOf(ConsumerConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers),
            StringDeserializer(),
            ByteArrayDeserializer()
        ).use { consumer ->
            val deadline = System.nanoTime() + waitLimit.inWholeNanoseconds
            while (consumer.partitionsFor(topic).isNullOrEmpty()) {
                if (System.nanoTime() > deadline) {
                    throw IllegalStateException("Waited $waitLimit for $topic to show")
                }
                Thread.sleep(CHECK_EVERY.inWholeMilliseconds)
            }
        }
    }

    /** The name of the topic that [generation] keeps its counts in */
    private fun reportTopicOf(generation: Int) = "${config.prefix}$REPORT_TOPIC.$generation"

    /** How [generation]'s Streams application is configured, with an ID and state of its own */
    private fun propertiesOf(generation: Int): Properties =
        Properties().apply {
            putAll(
                mapOf(
                    // Named with the prefix, so its topics and group go with the rest on a reset
                    StreamsConfig.APPLICATION_ID_CONFIG to "${config.prefix}$REPORT_TOPIC-app.$generation",
                    StreamsConfig.BOOTSTRAP_SERVERS_CONFIG to config.bootstrapServers,
                    StreamsConfig.PROCESSING_GUARANTEE_CONFIG to StreamsConfig.EXACTLY_ONCE_V2,
                    StreamsConfig.REPLICATION_FACTOR_CONFIG to config.replicationFactor.toInt(),
                    StreamsConfig.STATE_DIR_CONFIG to stateDirectory.resolve("$generation").toString()
                )
            )
        }

    /** Stops the generation this node reads, and closes its clients */
    override fun close() {
        current.getAndSet(null)?.close()
        producer.close()
        admin.close()
    }

    private companion object {
        const val REPORT_TOPIC = "product-sales-report"
        const val GENERATION_TOPIC = "product-sales-generation"
        const val CURRENT = "current"

        val FOLLOW_EVERY = 5.seconds
        val CHECK_EVERY = 100.milliseconds
        val REVENUE_REFRESH = 1.seconds
        val CLOSE_WAIT: JavaDuration = JavaDuration.ofSeconds(30)
        val POLL_WAIT: JavaDuration = JavaDuration.ofSeconds(5)

        /** How far back from a partition's end to look for its last record at first */
        const val LOOK_BACK = 16L
    }
}
