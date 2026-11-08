package io.dfox.commerce.infrastructure.order

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.*
import io.dfox.commerce.domain.order.*
import io.dfox.commerce.domain.product.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid

class InMemoryOrderRepositoryTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val repository = InMemoryOrderRepository()

    private fun placed(id: Uuid = Uuid.random(), placedAt: Instant = at) =
        Order.place(
            id,
            Uuid.random(),
            listOf(OrderLine(Uuid.random(), "SKU", ProductTranslations.default("Lamp", "A description").unwrap(), 2, Money.usd(1000).unwrap())),
            placedAt
        )

    @Test
    fun testFindByIdReturnsNullForUnknownOrder() = runBlocking {
        assertNull(repository.findById(Uuid.random()))
    }

    @Test
    fun testFindsWhatWasSaved() = runBlocking {
        val event = placed()

        repository.save(event).unwrap()

        assertEquals(Order.applyPlaced(event), repository.findById(event.orderId))
    }

    @Test
    fun testFindAllReturnsNewestFirst() = runBlocking {
        val oldest = placed(placedAt = at)
        val newest = placed(placedAt = at + 2.minutes)
        val middle = placed(placedAt = at + 1.minutes)
        listOf(oldest, newest, middle).forEach { repository.save(it).unwrap() }

        assertEquals(
            listOf(newest.orderId, middle.orderId, oldest.orderId),
            repository.findAll().map { it.id }
        )
    }

    @Test
    fun testSavingAnOrderTwiceFailsAndKeepsTheFirst() = runBlocking {
        val id = Uuid.random()
        val first = placed(id)
        repository.save(first).unwrap()

        assertEquals(OrderAlreadyExists(id), repository.save(placed(id, at + 1.minutes)).getError())
        assertEquals(Order.applyPlaced(first), repository.findById(id))
    }

    @Test
    fun testOnlyOneOfManyConcurrentSavesWins() = runBlocking {
        val id = Uuid.random()

        val results = (1..50).map {
            async(Dispatchers.Default) { repository.save(placed(id)) }
        }.awaitAll()

        assertEquals(1, results.count { it.isOk })
        assertEquals(1, repository.events.replayCache.size)
    }

    @Test
    fun testPublishesOnlySavedEvents() = runBlocking {
        val id = Uuid.random()
        val first = placed(id)
        repository.save(first).unwrap()
        val _ = repository.save(placed(id)).getError()

        assertEquals(listOf<OrderEvent>(first), repository.events.replayCache)
    }

    @Test
    fun testNewSubscriberGetsRecentEvents() = runBlocking {
        val event = placed()
        repository.save(event).unwrap()

        assertEquals(event, repository.events.first())
    }
}
