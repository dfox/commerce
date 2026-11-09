package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.catalog.published.ProductId
import com.github.michaelbull.result.Result
import kotlinx.coroutines.flow.SharedFlow
import kotlin.time.Instant

/** Each method that changes stock is atomic, so it maps to one database transaction. */
interface InventoryRepository {
    /** Saved events, starting with some recent ones for each new subscriber */
    val events: SharedFlow<InventoryEvent>

    /** The product's stock, or null if it has never had any */
    suspend fun findItem(productId: ProductId): InventoryItem?

    /**
     * How many of each product can be bought at [at], which is 0 for a product that has never had
     * stock. Stock held by a reservation that has expired by then counts as available, even if the
     * reservation hasn't been released yet. This doesn't change anything.
     */
    suspend fun findAvailability(productIds: Set<ProductId>, at: Instant): Map<ProductId, Int>

    /**
     * Each product's stock at [at], read together so that the numbers agree. As with
     * [findAvailability], an expired reservation's stock counts as available, a product that has
     * never had stock has none, and this doesn't change anything.
     */
    suspend fun findStock(productIds: Set<ProductId>, at: Instant): Map<ProductId, StockLevel>

    /** The product's saved events from [fromSequenceNumber] onwards, in order. */
    suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<InventoryEvent>

    suspend fun findReservation(id: ReservationId): Reservation?

    suspend fun receive(productId: ProductId, quantity: Int, at: Instant): Result<Unit, InventoryError>

    /**
     * Takes back the [quantities] of each product under [restockId], all or none. Taking back the
     * same restock again is refused with [StockAlreadyReturned].
     */
    suspend fun returnStock(
        restockId: RestockId,
        quantities: Map<ProductId, Int>,
        at: Instant
    ): Result<Unit, InventoryError>

    /**
     * Removes stock that isn't reserved. Reservations that are due to expire at [at] are released
     * first, so their stock can be removed.
     */
    suspend fun remove(productId: ProductId, quantity: Int, at: Instant): Result<Unit, InventoryError>

    /**
     * Holds stock for every line of [reservation], or for none of them. Reservations that are
     * due to expire at [at] are released first, so their stock and their holders are free again.
     * A holder with an active reservation already is refused with [ActiveReservationExists].
     *
     * @throws IllegalStateException if [reservation] isn't new and active, which indicates a bug
     */
    suspend fun reserve(reservation: Reservation, at: Instant): Result<Reservation, InventoryError>

    /** Stops an active reservation from expiring, while it's bought. Fails if it has expired at [at]. */
    suspend fun pin(id: ReservationId, at: Instant): Result<Reservation, InventoryError>

    /**
     * Lets a pinned reservation expire again, still holding its stock, such as when a payment
     * didn't go through.
     *
     * @throws IllegalStateException if the reservation is active, which indicates a bug because
     * [pin] must succeed first
     */
    suspend fun unpin(id: ReservationId): Result<Reservation, InventoryError>

    /**
     * Turns a pinned reservation's hold into a sale. Does nothing if it's already committed.
     *
     * @throws IllegalStateException if the reservation is active, which indicates a bug because
     * [pin] must succeed first
     */
    suspend fun commit(id: ReservationId, at: Instant): Result<Reservation, InventoryError>

    /**
     * Returns the reservation's stock. Does nothing if it's already released, so the result keeps
     * the original reason. A pinned reservation can't be released, because it may already have
     * been paid for.
     */
    suspend fun release(id: ReservationId, at: Instant): Result<Reservation, InventoryError>

    /** Releases the active reservations that are due to expire at [at], and returns how many. */
    suspend fun expireReservations(at: Instant): Int
}
