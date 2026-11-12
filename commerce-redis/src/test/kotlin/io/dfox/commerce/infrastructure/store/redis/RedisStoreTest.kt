package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreContract
import io.dfox.commerce.infrastructure.store.TestValue
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.lettuce.core.RedisClient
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

    // Each test has keys of its own, so tests never see each other's
    override fun store(): Store =
        RedisStore(
            RedisConfig(RedisTestServer.url, prefix = "test-${Uuid.random()}:"),
            codecs = listOf(StoreCodec(things, encode = { it.text.toByteArray() }, decode = { TestValue(String(it)) }))
        ).also { stores.add(it) }

    @AfterTest
    fun closeStores() = stores.forEach { it.close() }

    @Test
    fun testClearingDeletesEverythingUnderItsPrefixAndNothingElse() = runBlocking {
        val store = store() as RedisStore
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
        val store = store()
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
        val store = store()
        // Holds every command for a while, so the write is still waiting on MULTI when its caller gives up
        RedisClient.create(RedisTestServer.url).use { client ->
            client.connect().use { connection -> val _ = connection.sync().clientPause(PAUSE.inWholeMilliseconds) }
        }

        val _ = withTimeoutOrNull(PAUSE / 4) { store.write(StoreChanges().put(things, "a", TestValue("A"))) }
        store.write(StoreChanges().put(things, "b", TestValue("B")))

        assertEquals(TestValue("A"), store.find(things, "a"))
        assertEquals(TestValue("B"), store.find(things, "b"))
    }

    private companion object {
        val PAUSE = 400.milliseconds
    }
}
