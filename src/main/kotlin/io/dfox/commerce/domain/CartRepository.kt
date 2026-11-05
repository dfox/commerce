package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow
import kotlin.uuid.Uuid

/** How many snapshots changed, and why any carts' snapshots could not be updated */
data class SnapshotUpdates(
    val updated: Int,
    val failures: Map<Uuid, Exception>
)

interface CartRepository {
    /** Saved events, starting with up to [EVENT_REPLAY_SIZE] recent ones for each new subscriber */
    val events: SharedFlow<CartEvent>

    suspend fun findCart(id: Uuid): Cart?

    /**
     * The cart's saved events from [fromSequenceNumber] onwards, in order. Empty if there
     * are none, which includes a cart that doesn't exist.
     */
    suspend fun findEvents(cartId: Uuid, fromSequenceNumber: Int): List<CartEvent>

    suspend fun save(event: CartEvent): Result<Unit, CartRepositoryError>

    /**
     * Brings the snapshots up to date with the saved events. A cart that fails is reported
     * in the result and doesn't stop the others from being updated.
     * [findCart] is correct however far behind they are, but has more events to replay.
     */
    suspend fun updateSnapshots(): SnapshotUpdates

    companion object {
        const val EVENT_REPLAY_SIZE = 5
    }
}

