package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.order.ReturnId
import io.dfox.commerce.domain.cart.CartId
import io.dfox.commerce.domain.product.ProductId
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

    /** The cart's reservation that is holding stock at [now], including one that's completing */
    suspend fun findActiveReservation(cartId: CartId, now: Instant): Reservation?

    suspend fun receive(productId: ProductId, quantity: Int, at: Instant): Result<Unit, InventoryError>

    /**
     * Takes back the [quantities] of each product returned under [returnId], all or none. Returning
     * the same return again is refused with [StockAlreadyReturned].
     */
    suspend fun returnStock(
        returnId: ReturnId,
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
     * due to expire at [at] are released first, so their stock and their carts are free again.
     *
     * @throws IllegalStateException if [reservation] isn't new and active, which indicates a bug
     */
    suspend fun reserve(reservation: Reservation, at: Instant): Result<Reservation, InventoryError>

    /** Stops an active reservation from expiring. Fails if it has already expired at [at]. */
    suspend fun beginCompletion(id: ReservationId, at: Instant): Result<Reservation, InventoryError>

    /**
     * Makes a completing reservation active again, still holding its stock, so that it can be
     * completed again or expire. This is for a payment that didn't go through.
     *
     * @throws IllegalStateException if the reservation is active, which indicates a bug because
     * [beginCompletion] must succeed first
     */
    suspend fun abandonCompletion(id: ReservationId): Result<Reservation, InventoryError>

    /**
     * Turns a completing reservation's hold into a sale. Does nothing if it's already committed.
     *
     * @throws IllegalStateException if the reservation is active, which indicates a bug because
     * [beginCompletion] must succeed first
     */
    suspend fun commit(id: ReservationId, at: Instant): Result<Reservation, InventoryError>

    /**
     * Returns the reservation's stock. Does nothing if it's already released, so the result keeps
     * the original reason. A completing reservation can't be released, because its payment may
     * already have been taken.
     */
    suspend fun release(id: ReservationId, reason: ReleaseReason, at: Instant): Result<Reservation, InventoryError>

    /** Releases the active reservations that are due to expire at [at], and returns how many. */
    suspend fun expireReservations(at: Instant): Int
}
