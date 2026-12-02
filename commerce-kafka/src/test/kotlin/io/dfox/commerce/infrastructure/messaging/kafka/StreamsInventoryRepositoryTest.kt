package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.ActiveReservationExists
import io.dfox.commerce.domain.inventory.InsufficientStock
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.inventory.ReleaseReason
import io.dfox.commerce.domain.inventory.Reservation
import io.dfox.commerce.domain.inventory.ReservationLine
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.ReservationRequest
import io.dfox.commerce.domain.inventory.ReservationRequested
import io.dfox.commerce.domain.inventory.StockAlreadyReturned
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.inventory.StockShortage
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.Inventory.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.Inventory.StreamsReservationRepository
import io.dfox.commerce.infrastructure.messaging.kafka.Inventory.StreamsRestockRepository
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import kotlin.io.path.createTempDirectory
import kotlin.test.AfterTest
import io.dfox.commerce.domain.inventory.ReservationVersionConflict
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/** Stock, reservations and restocks saved through Kafka Streams, on a real broker */
class StreamsInventoryRepositoryTest {

    private val logs = TestLogs()
    // Their topics are still where they're saved, so they're made first, as KafkaTopics makes them
    private val stockLog = logs.log(TopicSpecs.stock)
    private val reservationsLog = logs.log(TopicSpecs.reservations)
    private val inventoryLog = logs.log(TopicSpecs.inventory)
    private val nodes = mutableListOf<StreamsAggregates>()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val productId = ProductId.random()

    @AfterTest
    fun close() {
        scope.cancel()
        nodes.forEach { it.close() }
        logs.close()
    }

    private suspend fun node(): StreamsAggregates =
        StreamsAggregates(logs.config, createTempDirectory("aggregates-test"), waitLimit = 1.minutes)
            .also { aggregates ->
                nodes.add(aggregates)
                aggregates.start(scope)
            }

    /** A new reservation for [holder] of one of the product, expiring at [expiresAt], with an ID in its holder's partition */
    private fun requested(reservations: ReservationRepository, holder: String, expiresAt: Instant = at + 10.minutes): ReservationRequested =
        Reservation.request(
            ReservationRequest(reservations.newId(holder), holder, listOf(ReservationLine(productId, 1)), expiresAt),
            at
        )

    @Test
    fun `changes to one product from two nodes at once are each run in turn`() = runBlocking {
        val first = StreamsInventoryRepository(node())
        val second = StreamsInventoryRepository(node())
        first.change(productId, StockChange.Receive(quantity = 6, at)).unwrap()

        val holds: List<Result<Unit, InventoryError>> = (1..8)
            .map { n ->
                val inventory = if (n % 2 == 0) first else second
                async(Dispatchers.Default) { inventory.change(productId, StockChange.Hold(ReservationId.random(), 1, at + 10.minutes, at)) }
            }
            .map { it.await() }

        assertEquals(6, holds.count { it.isOk })
        assertEquals(List(2) { InsufficientStock(listOf(StockShortage(productId, requested = 1, available = 0))) }, holds.mapNotNull { it.getError() })
        assertEquals(0, first.findItem(productId)?.availableAt(at))
        assertEquals((1..7).toList(), first.findEvents(productId, 0).map { it.sequenceNumber })
        assertEquals(7, stockLog.readAll().toList().size)
    }

    @Test
    fun `a change that's done already saves nothing and a restock comes back once`() = runBlocking {
        val inventory = StreamsInventoryRepository(node())
        val restockId = RestockId.random()
        inventory.change(productId, StockChange.Return(quantity = 2, restockId, at)).unwrap()

        inventory.change(productId, StockChange.Commit(ReservationId.random(), at)).unwrap()

        assertEquals(StockAlreadyReturned(restockId), inventory.change(productId, StockChange.Return(quantity = 2, restockId, at)).getError())
        assertEquals(2, inventory.findItem(productId)?.onHand)
        assertEquals(1, inventory.findItem(productId)?.version)
    }

    @Test
    fun `a holder has one open reservation at a time and they come due soonest first`() = runBlocking {
        val reservations = StreamsReservationRepository(node())
        val later = requested(reservations, "cart-1", expiresAt = at + 20.minutes)
        reservations.save(later).unwrap()

        val again = requested(reservations, "cart-1")
        assertEquals(ActiveReservationExists(Reservation.applyRequested(later)), reservations.save(again).getError())

        val released = checkNotNull(Reservation.applyRequested(later).release(ReleaseReason.REQUESTED, at).unwrap())
        reservations.save(released).unwrap()
        reservations.save(again).unwrap()
        val sooner = requested(reservations, "cart-2", expiresAt = at + 5.minutes)
        reservations.save(sooner).unwrap()

        val due = reservations.findDue(at + 30.minutes, after = null, size = 10).items.map { it.id }
        assertEquals(listOf(sooner.reservationId, again.reservationId), due)
        assertEquals(4, reservationsLog.readAll().toList().size)
    }

    @Test
    fun `a restock is recorded and published once`() = runBlocking {
        val restocks = StreamsRestockRepository(node())
        val restocked = StockRestocked(RestockId.random())

        restocks.save(restocked).unwrap()

        assertEquals(StockAlreadyReturned(restocked.restockId), restocks.save(restocked).getError())
        assertEquals(restocked, restocks.findRestock(restocked.restockId))
        assertEquals(listOf(restocked), inventoryLog.readAll().toList().map { it.event.unwrap() })
    }

    @Test
    fun `a change to a reservation from an older version is refused`() = runBlocking {
        val reservations = StreamsReservationRepository(node())
        val requested = requested(reservations, "cart-1")
        reservations.save(requested).unwrap()
        val held = Reservation.applyRequested(requested).held(at).unwrap()
        reservations.save(held).unwrap()

        assertEquals(ReservationVersionConflict(requested.reservationId, 1, 1), reservations.save(held).getError())
    }
}
