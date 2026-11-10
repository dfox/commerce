package io.dfox.commerce.infrastructure.store

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** A value the contract tests keep, which says nothing about the domain */
data class TestValue(val text: String)

/**
 * What every [Store] must do, whether it's in memory or on a server, so that a test that uses the
 * store in memory holds for the real one
 */
abstract class StoreContract {

    /** A new, empty store that can keep [things] */
    protected abstract fun store(): Store

    protected val things = ValueSpec<TestValue>("things")

    private val store by lazy { store() }

    @Test
    fun testFindsWhatWasPutAndNothingForAKeyWithNoValue() = runBlocking {
        store.write(StoreChanges().put(things, "a", TestValue("A")))

        assertEquals(TestValue("A"), store.find(things, "a"))
        assertNull(store.find(things, "b"))
    }

    @Test
    fun testFindsSeveralAtOnceLeavingOutKeysWithNoValue() = runBlocking {
        store.write(StoreChanges().put(things, "a", TestValue("A")).put(things, "b", TestValue("B")))

        assertEquals(mapOf("a" to TestValue("A"), "b" to TestValue("B")), store.findAll(things, listOf("a", "b", "c")))
    }

    @Test
    fun testAPutReplacesAValueAndADeleteRemovesIt() = runBlocking {
        store.write(StoreChanges().put(things, "a", TestValue("A")))
        store.write(StoreChanges().put(things, "a", TestValue("A2")))
        assertEquals(TestValue("A2"), store.find(things, "a"))

        store.write(StoreChanges().delete(things, "a"))

        assertNull(store.find(things, "a"))
    }

    @Test
    fun testAnIndexKeepsItsMembersInOrderOfTheirBytesAndReadsAfterAPlace() = runBlocking {
        val changes = StoreChanges()
        listOf("b", "é", "a", "Z", "c").forEach { changes.index("letters", it) }
        store.write(changes)

        assertEquals(listOf("Z", "a"), store.findMembers("letters", after = null, limit = 2))
        assertEquals(listOf("b", "c", "é"), store.findMembers("letters", after = "a", limit = 10))
        assertEquals(emptyList(), store.findMembers("other", after = null, limit = 10))
    }

    @Test
    fun testUnindexingRemovesAMember() = runBlocking {
        store.write(StoreChanges().index("letters", "a").index("letters", "b"))

        store.write(StoreChanges().unindex("letters", "a"))

        assertEquals(listOf("b"), store.findMembers("letters", after = null, limit = 10))
    }

    @Test
    fun testOnlyOneHolderHasAClaimUntilItGivesItUp() = runBlocking {
        assertNull(store.claim("skus", "SKU-1", "product-1"))
        assertNull(store.claim("skus", "SKU-1", "product-1"))
        assertEquals("product-1", store.claim("skus", "SKU-1", "product-2"))

        // Another holder can't give it up
        store.unclaim("skus", "SKU-1", "product-2")
        assertEquals("product-1", store.claim("skus", "SKU-1", "product-2"))

        store.unclaim("skus", "SKU-1", "product-1")
        assertNull(store.claim("skus", "SKU-1", "product-2"))
    }

    @Test
    fun testOnlyOneOfManyClaimingAtOnceGetsIt() = runBlocking {
        val results = (1..50).map { holder ->
            async(Dispatchers.Default) { store.claim("skus", "SKU-1", "product-$holder") }
        }.awaitAll()

        assertEquals(1, results.count { it == null })
    }

    @Test
    fun testKeepsTheLatestPositionWrittenForEachStream() = runBlocking {
        store.write(StoreChanges().position("products", "p0", "0@1").position("products", "p1", "1@2"))
        store.write(StoreChanges().position("products", "p0", "0@5"))

        assertEquals(mapOf("p0" to "0@5", "p1" to "1@2"), store.findPositions("products"))
        assertEquals(emptyMap(), store.findPositions("orders"))
    }

    @Test
    fun testAWriteMakesAValueItsIndexAndItsPositionTogether() = runBlocking {
        store.write(
            StoreChanges()
                .put(things, "a", TestValue("A"))
                .index("things-by-text", "A:a")
                .position("things", "p0", "0@0")
        )

        assertEquals(TestValue("A"), store.find(things, "a"))
        assertEquals(listOf("A:a"), store.findMembers("things-by-text", after = null, limit = 10))
        assertEquals(mapOf("p0" to "0@0"), store.findPositions("things"))
    }
}
