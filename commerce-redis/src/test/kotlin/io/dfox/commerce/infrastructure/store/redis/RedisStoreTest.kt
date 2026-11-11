package io.dfox.commerce.infrastructure.store.redis

import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreContract
import io.dfox.commerce.infrastructure.store.TestValue
import io.dfox.commerce.infrastructure.store.StoreChanges
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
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
}
