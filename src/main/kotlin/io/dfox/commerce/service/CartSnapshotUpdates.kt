package io.dfox.commerce.service

import io.dfox.commerce.domain.CartRepository
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.slf4j.LoggerFactory
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

private val logger = LoggerFactory.getLogger("io.dfox.commerce.service.CartSnapshotUpdates")

/** Updates the cart snapshots after every [interval], until this scope is cancelled */
fun CoroutineScope.launchCartSnapshotUpdates(
    cartRepository: CartRepository,
    interval: Duration = 5.seconds
): Job = launch(Dispatchers.Default) {
    while (true) {
        delay(interval)
        try {
            val updates = cartRepository.updateSnapshots()
            if (updates.updated > 0) {
                logger.info("Updated ${updates.updated} cart snapshots")
            }
            updates.failures.forEach { (cartId, e) ->
                logger.error("Could not update snapshot for cart $cartId", e)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Reads are still correct with old snapshots, so try again next time
            logger.error("Could not update cart snapshots", e)
        }
    }
}
