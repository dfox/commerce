package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreContract
import io.dfox.commerce.infrastructure.store.TestValue
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.lettuce.core.RedisClient
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.milliseconds
import kotlin.uuid.Uuid

/** The store on a real Redis, held to the same contract as the store in memory */
class RedisStoreTest : StoreContract() {

    private val stores = mutableListOf<RedisStore>()

    override fun store(): Store = redisStore()

    // Each test has keys of its own, so tests never see each other's
    private fun redisStore(writers: Int? = null): RedisStore {
        val config = RedisConfig(RedisTestServer.url, prefix = "test-${Uuid.random()}:")
        val codecs = listOf(StoreCodec(things, encode = { it.text.toByteArray() }, decode = { TestValue(String(it)) }))
        val store = writers?.let { RedisStore(config, codecs, it) } ?: RedisStore(config, codecs)
        stores.add(store)
        return store
    }

    @AfterTest
    fun closeStores() = stores.forEach { it.close() }

    @Test
    fun testClearingDeletesEverythingUnderItsPrefixAndNothingElse() = runBlocking {
        val store = redisStore()
        val other = store()
        store.write(StoreChanges().put(things, "a", TestValue("a1")).index("letters", "a").position("products", "p0", "0@1"))
        other.write(StoreChanges().put(things, "a", TestValue("a2")))

        store.clear()

        assertNull(store.find(things, "a"))
        assertEquals(emptyList(), store.findMembers("letters", after = null, limit = 10))
        assertEquals(emptyMap(), store.findPositions("products"))
        assertEquals(TestValue("a2"), other.find(things, "a"))
    }

    @Test
    fun testAWriteWithAValueThatCantBeEncodedChangesNothingAndTheNextWriteIsMade() = runBlocking {
        val store = store()
        val unknown = ValueSpec<TestValue>("no-codec")

        assertFailsWith<IllegalArgumentException> {
            store.write(StoreChanges().put(things, "a", TestValue("A")).put(unknown, "b", TestValue("B")))
        }
        store.write(StoreChanges().put(things, "c", TestValue("C")))

        assertNull(store.find(things, "a"))
        assertEquals(TestValue("C"), store.find(things, "c"))
    }

    @Test
    fun testAWriteRefusedByItsFenceLeavesTheNextWriteToBeMade() = runBlocking {
        // One connection for writing, so the next write is on the one the refused write left
        val store = redisStore(writers = 1)
        val epoch = store.claim("things", "p0")
        val _ = store.claim("things", "p0")

        assertFailsWith<IllegalStateException> {
            store.write(StoreChanges().put(things, "a", TestValue("A")).fence("things", "p0", epoch))
        }
        store.write(StoreChanges().put(things, "b", TestValue("B")))

        assertEquals(TestValue("B"), store.find(things, "b"))
    }

    @Test
    fun testAWriteWhoseCallerStopsWaitingFinishesAndTheNextWriteIsMade() = runBlocking {
        // One connection for writing, so the next write waits for the first and uses its connection
        val store = redisStore(writers = 1)
        // Holds every command for a while, so the write is still waiting on MULTI when its caller gives up
        RedisClient.create(RedisTestServer.url).use { client ->
            client.connect().use { connection -> val _ = connection.sync().clientPause(PAUSE.inWholeMilliseconds) }
        }

        val _ = withTimeoutOrNull(PAUSE / 4) { store.write(StoreChanges().put(things, "a", TestValue("A"))) }
        store.write(StoreChanges().put(things, "b", TestValue("B")))

        assertEquals(TestValue("A"), store.find(things, "a"))
        assertEquals(TestValue("B"), store.find(things, "b"))
    }

    @Test
    fun testWritesMadeAtTheSameTimeAreAllMade() = runBlocking {
        val store = store()

        coroutineScope {
            (1..50).forEach { n -> launch { store.write(StoreChanges().put(things, "$n", TestValue("$n")).index("numbers", "$n")) } }
        }

        assertEquals((1..50).associate { "$it" to TestValue("$it") }, store.findAll(things, (1..50).map { "$it" }))
        assertEquals(50, store.findMembers("numbers", after = null, limit = 100).size)
    }

    private companion object {
        val PAUSE = 400.milliseconds
    }
}
