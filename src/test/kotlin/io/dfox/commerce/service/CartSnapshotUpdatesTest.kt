package io.dfox.commerce.service

import io.dfox.commerce.domain.CartRepository
import io.dfox.commerce.domain.InMemoryCartRepository
import io.dfox.commerce.domain.SnapshotUpdates
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import java.util.concurrent.atomic.AtomicInteger
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds

class CartSnapshotUpdatesTest {

    /** Fails its first update, and completes [updatedAgain] on a later one */
    private class FailingOnceCartRepository(
        private val delegate: CartRepository = InMemoryCartRepository()
    ) : CartRepository by delegate {

        val updates = AtomicInteger()
        val updatedAgain = CompletableDeferred<Unit>()

        override suspend fun updateSnapshots(): SnapshotUpdates {
            if (updates.incrementAndGet() == 1) {
                throw IllegalStateException("Update failed")
            }
            updatedAgain.complete(Unit)
            return delegate.updateSnapshots()
        }
    }

    @Test
    fun `updates continue after a failure until cancelled`() = runBlocking {
        val repository = FailingOnceCartRepository()

        val updates = launchCartSnapshotUpdates(repository, 1.milliseconds)
        withTimeout(10.seconds) { repository.updatedAgain.await() }

        updates.cancel()
        updates.join()

        assertTrue(updates.isCancelled)
    }
}
