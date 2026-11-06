package io.dfox.commerce.service

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.InMemoryInventoryRepository
import io.dfox.commerce.domain.InventoryRepository
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.ReleaseReason
import io.dfox.commerce.domain.Reservation
import io.dfox.commerce.domain.ReservationLine
import io.dfox.commerce.domain.ReservationStatus
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ReservationExpiryTest {

    /** Fails its first sweep, and completes [sweptAgain] after a later one */
    private class FailingOnceInventoryRepository(
        private val delegate: InventoryRepository = InMemoryInventoryRepository()
    ) : InventoryRepository by delegate {

        val sweeps = AtomicInteger()
        val sweptAgain = CompletableDeferred<Unit>()

        override suspend fun expireReservations(at: Instant): Int {
            if (sweeps.incrementAndGet() == 1) {
                throw IllegalStateException("Sweep failed")
            }
            val expired = delegate.expireReservations(at)
            sweptAgain.complete(Unit)
            return expired
        }
    }

    @Test
    fun `sweeps release expired reservations and continue after a failure until cancelled`() = runBlocking {
        val repository = FailingOnceInventoryRepository()
        val productId = Uuid.random()
        val startedAt = Instant.parse("2026-01-01T12:00:00Z")
        val reservation = Reservation(
            Uuid.random(),
            Uuid.random(),
            1,
            listOf(ReservationLine(productId, 2, Money.usd(1000))),
            startedAt + 10.minutes
        )
        repository.receive(productId, 5, startedAt).unwrap()
        val _ = repository.reserve(reservation, startedAt).unwrap()

        val expiry = launchReservationExpiry(repository, 1.milliseconds) { startedAt + 11.minutes }
        withTimeout(10.seconds) { repository.sweptAgain.await() }

        expiry.cancel()
        expiry.join()

        assertTrue(expiry.isCancelled)
        assertEquals(
            ReservationStatus.Released(ReleaseReason.EXPIRED),
            repository.findReservation(reservation.id)?.status
        )
        assertEquals(0, repository.findItem(productId)?.reserved)
    }
}
