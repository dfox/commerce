package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.infrastructure.store.StoreCodec
import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** How a repository keeps its copy of its topic in a store, tried on a count of each key's messages */
class EventSourcedRepositoryProjectionTest {

    private val servers = TestServers(codecs = listOf(MessageCounts.CODEC))

    @AfterTest
    fun closeServers() = servers.close()

    private val log = servers.messages("messages")
    private val store = WriteRecordingStore(servers.store)

    /** How many messages each key has had, which the projection counts */
    private class MessageCounts(
        log: EventLog<TestMessage>,
        store: Store,
        flushEvery: Int = FLUSH_EVERY,
        ownership: Ownership = SoleOwner
    ) : EventSourcedRepository<String, TestMessage>(
        AggregateLog(log, ownership),
        store,
        TestMessage::key,
        flushEvery
    ) {

        suspend fun save(message: TestMessage) = withLock(message.key) { record(message) }

        /** Saves [message] only if its key has had [expected] messages, as a version check does */
        suspend fun save(message: TestMessage, expected: Int): Boolean =
            withLock(message.key) {
                if ((store.find(COUNTS, message.key) ?: 0) != expected) {
                    false
                }
                else {
                    record(message)
                    true
                }
            }

        suspend fun findCount(key: String): Int? = read(key) { store.find(COUNTS, key) }

        override suspend fun readAhead(events: List<TestMessage>, batch: StoreBatch) =
            batch.readAhead(COUNTS, events.map { it.key })

        override suspend fun apply(event: TestMessage, batch: StoreBatch) {
            batch.put(COUNTS, event.key, (batch.find(COUNTS, event.key) ?: 0) + 1)
        }

        companion object {
            val COUNTS = ValueSpec<Int>("counts")

            val CODEC = StoreCodec(COUNTS, encode = { it.toString().toByteArray() }) { String(it).toInt() }
        }
    }

    /** Records every write it makes, and the keys of every read, to show how a projection batches them */
    private class WriteRecordingStore(private val delegate: Store) : Store by delegate {
        val writes = CopyOnWriteArrayList<StoreChanges>()

        val reads = CopyOnWriteArrayList<List<String>>()

        override suspend fun <V : Any> find(spec: ValueSpec<V>, key: String): V? {
            reads.add(listOf(key))
            return delegate.find(spec, key)
        }

        override suspend fun <V : Any> findAll(spec: ValueSpec<V>, keys: Collection<String>): Map<String, V> {
            reads.add(keys.toList())
            return delegate.findAll(spec, keys)
        }

        override suspend fun write(changes: StoreChanges) {
            delegate.write(changes)
            writes.add(changes)
        }
    }

    /** Simulates a write whose answer is lost once, the first time, after the store made it */
    private class LostAnswerStore(private val delegate: Store) : Store by delegate {
        @Volatile
        private var failed = false

        override suspend fun write(changes: StoreChanges) {
            delegate.write(changes)
            if (!failed) {
                failed = true
                throw IllegalStateException("No answer from the store")
            }
        }
    }

    /**
     * Simulates a log that confirms a record a moment before a reader can see it, as Kafka does when
     * a transaction is committed before every partition shows it. The first read after a publish
     * leaves that record out.
     */
    private class LaggingLog(private val delegate: EventLog<TestMessage>) : EventLog<TestMessage> by delegate {
        @Volatile
        private var hidden: LogPosition? = null

        @IgnorableReturnValue
        override suspend fun publish(event: TestMessage, epoch: Long): LogPosition = delegate.publish(event, epoch).also { hidden = it }

        override fun readAll(after: Collection<LogPosition>, streams: (String) -> Boolean): Flow<LogRecord<TestMessage>> =
            flow {
                val hide = hidden.also { hidden = null }
                delegate.readAll(after, streams).collect { record -> if (record.position != hide) emit(record) }
            }
    }

    private fun message(key: String, text: String = "$key text") = TestMessage(key, text)

    /**
     * A node that owns only [streams], each claimed with the epoch given, which it holds until a
     * later claim is made in [claims], or for good without them
     */
    /** Simulates a node whose streams can be taken from it, as a rebalance does */
    private class Movable(@Volatile var streams: Map<String, Long>) : Ownership {
        override fun owned(): Map<String, Long> = streams

        override suspend fun holds(stream: String, epoch: Long): Boolean = true
    }

    /** Simulates a rebalance that takes every stream from [ownership] just after a record is published */
    private class RebalancingLog(
        private val delegate: EventLog<TestMessage>,
        private val ownership: Movable
    ) : EventLog<TestMessage> by delegate {
        @IgnorableReturnValue
        override suspend fun publish(event: TestMessage, epoch: Long): LogPosition =
            delegate.publish(event, epoch).also { ownership.streams = emptyMap() }
    }

    private class Owning(private val streams: Map<String, Long>, private val claims: StreamClaims? = null) : Ownership {
        override fun owned(): Map<String, Long> = streams

        override suspend fun holds(stream: String, epoch: Long): Boolean = claims?.let { it.latest(stream) == epoch } ?: true
    }

    /** A node whose streams change when [streams] is set, as when partitions move */
    private class MovingOwnership(@Volatile var streams: Map<String, Long>) : Ownership {
        override fun owned(): Map<String, Long> = streams

        override suspend fun holds(stream: String, epoch: Long): Boolean = streams[stream] == epoch
    }

    /** Two keys whose messages go to different streams of [log] */
    private fun keysInTwoStreams(): Pair<String, String> {
        val keys = ('a'..'z').map { it.toString() }
        val first = keys.first()
        val second = keys.first { log.streamOf(message(it)) != log.streamOf(message(first)) }
        return first to second
    }

    /** Runs [block] as a subscription's handler does, reading the store once it has caught up */
    private suspend fun <T> caughtUp(block: suspend () -> T): T = withContext(CaughtUpReads.element) { block() }

    private fun puts(changes: StoreChanges) = changes.changes.filterIsInstance<StoreChanges.Change.Put<*>>()

    @Test
    fun testASaveIsInTheStoreWhenItReturns() = runBlocking {
        val counts = MessageCounts(log, store)

        counts.save(message("a"))
        counts.save(message("a"))

        assertEquals(2, store.find(MessageCounts.COUNTS, "a"))
        // The one stream the key is in
        assertEquals(1, store.findPositions("messages").size)
    }

    @Test
    fun testASaveWaitsForItsEventEvenIfTheLogShowsItLate() = runBlocking {
        MessageCounts(LaggingLog(log), store).save(message("a"))

        assertEquals(1, store.find(MessageCounts.COUNTS, "a"))
    }

    @Test
    fun testARepositoryStartsFromWhereTheStoreGotTo() = runBlocking {
        MessageCounts(log, store).save(message("a"))
        val again = MessageCounts(log, store)

        again.save(message("a"))

        // Had it read the topic from the start, the first message would count twice
        assertEquals(2, again.findCount("a"))
    }

    @Test
    fun testAStoreThatIsBehindCatchesUpFromTheTopic() = runBlocking {
        log.publish(message("a"))
        log.publish(message("b"))

        assertEquals(1, MessageCounts(log, store).findCount("a"))
    }

    @Test
    fun testAHandlersReadSeesAnEventThatReachedTheTopicBeforeTheRepositoryProjectedIt() = runBlocking {
        val counts = MessageCounts(log, store)
        counts.save(message("a"))

        // As a save's event is, between its transaction committing, which lets other contexts
        // hear of it, and the projection writing it to the store
        log.publish(message("a"))

        assertEquals(2, caughtUp { counts.findCount("a") })
    }

    @Test
    fun testAReadOutsideAHandlerTakesTheStoreAsItIs() = runBlocking {
        val counts = MessageCounts(log, store)
        counts.save(message("a"))

        log.publish(message("a"))

        assertEquals(1, counts.findCount("a"))
        counts.save(message("a"))
        // A save brings the store up to the topic's end
        assertEquals(3, counts.findCount("a"))
    }

    @Test
    fun testANodeProjectsOnlyTheStreamsItOwns() = runBlocking {
        val (owned, other) = keysInTwoStreams()
        log.publish(message(owned))
        log.publish(message(other))

        val counts = MessageCounts(log, store, ownership = Owning(mapOf(log.streamOf(message(owned)) to 1)))

        assertEquals(1, counts.findCount(owned))
        assertEquals(null, counts.findCount(other))
        assertEquals(setOf(log.streamOf(message(owned))), store.findPositions("messages").keys)
    }

    @Test
    fun testANodeThatLostItsStreamWithoutKnowingCantWriteOverTheNewOwnersCopy() = runBlocking {
        val claims = StoreClaims(store)
        val stream = log.streamOf(message("a"))
        val stale = MessageCounts(log, store, ownership = Owning(mapOf(stream to claims.claim(stream)), claims))
        stale.save(message("a"))

        // Another node takes the stream over, while this one still thinks it owns it
        val epoch = claims.claim(stream)
        log.claim(stream, epoch)
        val current = MessageCounts(log, store, ownership = Owning(mapOf(stream to epoch), claims))
        current.save(message("a"))

        val _ = assertFailsWith<IllegalStateException> { stale.save(message("a")) }
        // The log has the stale node's event, but leaves it out
        assertEquals(2, current.findCount("a"))
    }

    @Test
    fun testASaveWhoseStreamMovesBeforeItIsProjectedSaysSoAtOnce() = runBlocking {
        val stream = log.streamOf(message("a"))
        val ownership = Movable(mapOf(stream to 1))
        val moving = MessageCounts(RebalancingLog(log, ownership), store, ownership = ownership)

        val moved = assertFailsWith<StreamMoved> { moving.save(message("a")) }
        assertEquals(stream, moved.stream)
    }

    @Test
    fun testANodeThatTakesAStreamOverChecksASaveAgainstThePreviousOwnersLastSave() = runBlocking {
        val (moving, other) = keysInTwoStreams()
        val stream = log.streamOf(message(moving))
        val previous = MessageCounts(log, store, ownership = Owning(mapOf(stream to 1)))
        assertEquals(true, previous.save(message(moving), expected = 0))
        // A node that has already projected the stream it owns
        val ownership = MovingOwnership(mapOf(log.streamOf(message(other)) to 1))
        val next = MessageCounts(log, store, ownership = ownership)
        assertEquals(null, next.findCount(other))

        // The previous owner's second save reaches the topic, and it stops before projecting it
        log.publish(message(moving))
        ownership.streams = ownership.streams + (stream to 2)

        // A save made knowing only the first save conflicts with the second
        assertEquals(false, next.save(message(moving), expected = 1))
        assertEquals(2, next.findCount(moving))
    }

    @Test
    fun testEventsReadTogetherAreWrittenOnceEachBatchWithEachValueAsTheLastLeftIt() = runBlocking {
        repeat(5) { log.publish(message("a")) }

        assertEquals(5, MessageCounts(log, store, flushEvery = 2).findCount("a"))
        // Two full batches, and the one left over
        assertEquals(listOf(1, 1, 1), store.writes.map { puts(it).size })
        assertEquals(listOf(2, 4, 5), store.writes.map { puts(it).single().value })
    }

    @Test
    fun testABatchReadsWhatItsEventsNeedInOneRequest() = runBlocking {
        val counts = MessageCounts(log, store)
        listOf("a", "b", "c").forEach { counts.save(message(it)) }
        store.reads.clear()
        listOf("a", "b", "c", "a").forEach { log.publish(message(it)) }

        assertEquals(3, caughtUp { counts.findCount("a") })
        // The batch's one request, which reads a once, in the order of its streams, and then the
        // count the test asked for
        assertEquals(2, store.reads.size)
        assertEquals(setOf("a", "b", "c"), store.reads[0].toSet())
        assertEquals(3, store.reads[0].size)
        assertEquals(listOf("a"), store.reads[1])
    }

    @Test
    fun testSavesWaitingTogetherAreAllInTheStoreWhenTheyReturn() = runBlocking(Dispatchers.Default) {
        val counts = MessageCounts(log, store)
        val keys = (1..10).map { "k$it" }

        (1..50).map { i -> async { counts.save(message(keys[i % keys.size])) } }.awaitAll()

        keys.forEach { key -> assertEquals(5, counts.findCount(key)) }
    }

    @Test
    fun testAnEventThatLandedWithoutAConfirmationIsFoundOnTheNextRead() = runBlocking {
        val counts = MessageCounts(FailingLog(log, lands = true), store)
        val _ = assertFailsWith<IllegalStateException> { counts.save(message("a")) }

        assertEquals(1, counts.findCount("a"))
        counts.save(message("a"))
        assertEquals(2, counts.findCount("a"))
    }

    @Test
    fun testAnEventThatNeverLandedLeavesTheStoreAsItWas() = runBlocking {
        val counts = MessageCounts(FailingLog(log, lands = false), store)
        val _ = assertFailsWith<IllegalStateException> { counts.save(message("a")) }

        assertEquals(null, counts.findCount("a"))
    }

    @Test
    fun testAWriteWhoseAnswerWasLostIsNotAppliedTwice() = runBlocking {
        val counts = MessageCounts(log, LostAnswerStore(store))
        val _ = assertFailsWith<IllegalStateException> { counts.save(message("a")) }

        counts.save(message("a"))

        // The store had the first message, so the projection carried on from there
        assertEquals(2, counts.findCount("a"))
    }
}
