package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.time.Instant

/** Why stock stopped being held: someone let it go, or its time ran out */
enum class ReleaseReason {
    REQUESTED,
    EXPIRED
}

sealed interface ReservationStatus {
    data object Active : ReservationStatus

    /** Held past its expiry, because whoever holds it is about to buy it. Unpinning makes it active again. */
    data object Pinned : ReservationStatus

    data object Committed : ReservationStatus

    data class Released(val reason: ReleaseReason) : ReservationStatus
}

data class ReservationLine(val productId: ProductId, val quantity: Int) {
    init {
        if (quantity < 1) {
            throw IllegalArgumentException("Invalid quantity: $quantity")
        }
    }
}

/**
 * Stock held for [holder] until [expiresAt]. The holder is whatever name the caller chose, such
 * as a cart's ID, and means nothing to inventory, except that a holder can only hold one active
 * reservation at a time, so two requests for the same holder can't both hold stock. A pinned one
 * is being bought, so it doesn't count.
 */
data class Reservation(
    val id: ReservationId,
    val holder: String,
    val lines: List<ReservationLine>,
    val expiresAt: Instant,
    val status: ReservationStatus = ReservationStatus.Active
) {
    init {
        if (lines.isEmpty()) {
            throw IllegalArgumentException("Reservation has no lines: $id")
        }
        if (lines.distinctBy { it.productId }.size != lines.size) {
            throw IllegalArgumentException("Reservation repeats a product: $id")
        }
    }

    /** Each product held, once, since no line repeats one */
    val productIds: Set<ProductId>
        get() = lines.map { it.productId }.toSet()

    fun isExpiredAt(at: Instant): Boolean =
        status == ReservationStatus.Active && at >= expiresAt
}
