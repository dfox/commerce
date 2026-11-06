package io.dfox.commerce.service

import io.dfox.commerce.domain.InventoryRepository
import io.dfox.commerce.domain.now
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private val logger = LoggerFactory.getLogger("io.dfox.commerce.service.ReservationExpiry")

/** Releases expired reservations after every [interval], until this scope is cancelled */
fun CoroutineScope.launchReservationExpiry(
    inventoryRepository: InventoryRepository,
    interval: Duration = 5.seconds,
    clock: () -> Instant = ::now
): Job = launch(Dispatchers.Default) {
    while (true) {
        delay(interval)
        try {
            val expired = inventoryRepository.expireReservations(clock())
            if (expired > 0) {
                logger.info("Released $expired expired reservations")
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Reservations are still checked for expiry when used, so try again next time
            logger.error("Could not release expired reservations", e)
        }
    }
}
