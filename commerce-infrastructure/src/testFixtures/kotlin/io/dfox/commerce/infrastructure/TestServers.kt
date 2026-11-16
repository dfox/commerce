package io.dfox.commerce.infrastructure

import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.TestMessage
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.infrastructure.search.opensearch.OpenSearchTestServer
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.infrastructure.store.redis.RedisTestServer
import io.dfox.commerce.service.now
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.io.path.createTempDirectory
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * A test's own topics, store and search index, on the Kafka, Redis and OpenSearch that every test
 * shares, so that a test uses them as the application does. Each is made when it's first asked
 * for. Logs have [partitions] partitions, and try a failed record again after [retryDelay], up to
 * [maxAttempts] times, by [clock]. Stores write the application's values, and [codecs] for any
 * of the test's own. Close it once the test is done.
 */
class TestServers(
    partitions: Int = 2,
    retryDelay: Duration = 200.milliseconds,
    maxAttempts: Int = 10,
    clock: () -> Instant = ::now,
    private val codecs: List<StoreCodec<*>> = emptyList()
) : AutoCloseable {

    private val logs = TestLogs(partitions, retryDelay, maxAttempts, clock)

    private val opened = CopyOnWriteArrayList<AutoCloseable>()

    // The containers start the first time they're asked for, which can take a minute while every
    // test class starts at once. A test class makes its servers before its tests run, so asking
    // here keeps that minute out of a test's own time limit, as `runTest`'s is.
    init {
        val _ = RedisTestServer.url
        val _ = OpenSearchTestServer.url
    }

    /**
     * The aggregates, saved through the topology a node runs, in-process, with their events and
     * what they publish on the test's topics
     */
    val aggregates: StreamsAggregates by lazy { logs.aggregates() }

    /** The sales report a node keeps on Kafka Streams, run in-process, reading the test's sales */
    val salesReport: ProductSalesReport by lazy { logs.salesReport() }

    /** The store the test's repositories share, as the application's do */
    val store: Store by lazy { newStore() }

    /** The log of [spec], one of the application's topics. Asking again gives the same log. */
    fun <E : Any> log(spec: TopicSpec<E>): EventLog<E> = logs.log(spec)

    /** [spec]'s log, for a repository to save to */
    fun <E : Any> aggregateLog(spec: TopicSpec<E>): AggregateLog<E> = AggregateLog(log(spec))

    /** A log of [TestMessage]s named [name], for a test of how logs are used rather than what's in them */
    fun messages(name: String): EventLog<TestMessage> = logs.messages(name)

    /** A store apart from [store], such as for a repository that starts again with an empty copy */
    fun newStore(): Store = RedisTestServer.store(StoreCodecs.all + codecs).also { opened.add(it) }

    /** A search index of its own, sorting by [sorts] */
    fun searchIndex(sorts: Set<String>): SearchIndex = OpenSearchTestServer.index(sorts).also { opened.add(it) }

    // Where aggregates on Kafka Streams read their replies, which stops when the servers close
    private val streams = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Aggregates on Kafka Streams on the broker, over the test's topics, as a node runs them, for a
     * test of what only Streams does, such as a node starting again from what its topics hold.
     * Each has stores of its own on disk, and a node that closes hands its tasks on. They're closed
     * with the servers, unless the test closes one first.
     */
    suspend fun startAggregates(): StreamsAggregates =
        StreamsAggregates(logs.config, createTempDirectory("aggregates"), waitLimit = 1.minutes)
            .also { aggregates ->
                opened.add(aggregates)
                aggregates.start(streams)
            }

    override fun close() {
        opened.forEach { it.close() }
        streams.cancel()
        logs.close()
    }
}
