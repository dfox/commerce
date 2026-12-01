package io.dfox.commerce.service.inventory

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.map
import com.github.michaelbull.result.onOk
import com.github.michaelbull.result.orElse
import com.github.michaelbull.result.recoverIf
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.service.now
import kotlin.time.Instant
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope

/**
 * Inventory as the other services use it. Each product's stock is its own aggregate, and a
 * reservation is another, so anything that spans products, such as holding stock for a cart, is a
 * process of separate saves rather than one change:
 *
 * - **A step is recorded on the reservation first**, and then each product is changed, so a step
 *   that stops part way can be found and finished. Committing is the one exception: the products
 *   sell first and the reservation records it last, so the step is repeated until it's recorded.
 * - **Every product's change can be repeated**, so finishing a step again changes nothing twice.
 * - **A hold expires on its own**, since each product knows when, so stock held by a reservation
 *   that stopped part way comes back without anything recording it.
 *
 * Its methods return the domain's errors without reporting them, so that the service calling it
 * reports each error once, as its own.
 *
 * @param items where each product's stock is saved
 * @param reservations where reservations are saved
 * @param restocks where finished restocks are recorded
 * @param clock the time, which tests set
 */
class Inventory(
    private val items: InventoryRepository,
    private val reservations: ReservationRepository,
    private val restocks: RestockRepository,
    private val clock: () -> Instant = ::now
) {
    /**
     * Chooses an ID for a new reservation, which inventory keeps with the holder's others.
     *
     * @param holder whoever will hold it, such as a cart's ID
     * @return the ID
     */
    fun newReservationId(holder: String): ReservationId = reservations.newId(holder)

    /**
     * Counts how many of each product can be bought. Stock held by a hold that has run out counts
     * as available, even before it's released.
     *
     * @param productIds the products
     * @param at the time to judge the holds by
     * @return how many of each can be bought, which is 0 for a product that has never had stock
     */
    suspend fun findAvailability(productIds: Set<ProductId>, at: Instant): Map<ProductId, Int> =
        findStock(productIds, at).mapValues { (_, stock) -> stock.available }

    /**
     * Finds each product's stock, counting holds as [findAvailability] does.
     *
     * @param productIds the products
     * @param at the time to judge the holds by
     * @return each product's stock level, with none for a product that has never had stock
     */
    suspend fun findStock(productIds: Set<ProductId>, at: Instant): Map<ProductId, StockLevel> {
        val found = items.findItems(productIds)
        return productIds.associateWith { id -> (found[id] ?: InventoryItem.create(id)).stockAt(at) }
    }

    /**
     * Finds a product's saved stock events.
     *
     * @param productId the product
     * @param fromSequenceNumber the first event's sequence number
     * @return the events from [fromSequenceNumber] onwards, in order
     */
    suspend fun findEvents(productId: ProductId, fromSequenceNumber: Int): List<InventoryEvent> =
        items.findEvents(productId, fromSequenceNumber)

    /**
     * Finds a reservation as it is now.
     *
     * @param id the reservation's ID
     * @return the reservation, or null if there's no such reservation
     */
    suspend fun findReservation(id: ReservationId): Reservation? = reservations.findReservation(id)

    /**
     * Adds stock that arrived, such as a delivery.
     *
     * @param productId the product
     * @param quantity how many
     * @param at when it arrived
     * @return nothing if it's received, or the [InventoryError] saying why it can't be
     */
    suspend fun receive(productId: ProductId, quantity: Int, at: Instant): Result<Unit, InventoryError> =
        changeItem(productId, StockChange.Receive(quantity, at))

    /**
     * Receives a product's first stock, and does nothing if it has had stock before, as a seed
     * does, so that seeding again, or from two nodes at once, never receives it twice.
     *
     * @param productId the product
     * @param quantity how many
     * @param at when it arrived
     * @return nothing if it's received, or was before, or the [InventoryError] saying why it can't
     * be
     */
    suspend fun receiveFirst(productId: ProductId, quantity: Int, at: Instant): Result<Unit, InventoryError> =
        changeItem(productId, StockChange.ReceiveFirst(quantity, at))

    /**
     * Removes stock that isn't held. Stock held by a hold that has run out can be removed.
     *
     * @param productId the product
     * @param quantity how many
     * @param at when it left
     * @return nothing if it's removed, or the [InventoryError] saying why it can't be, such as
     * [InsufficientStock]
     */
    suspend fun remove(productId: ProductId, quantity: Int, at: Instant): Result<Unit, InventoryError> =
        changeItem(productId, StockChange.Remove(quantity, at))

    /**
     * Takes back the [quantities] of each product under [restockId]. Every product checks its
     * part before any is changed, so a part that can't come back changes nothing. A product that
     * already took its part back is passed over, so a return that stopped part way finishes when
     * it's tried again. Once it has finished, trying again is refused with [StockAlreadyReturned].
     *
     * @param restockId the name the stock comes back under
     * @param quantities how many of each product come back
     * @param at when it came back
     * @return nothing if every product took its part back, or the [InventoryError] saying why one
     * can't
     */
    suspend fun returnStock(
        restockId: RestockId,
        quantities: Map<ProductId, Int>,
        at: Instant
    ): Result<Unit, InventoryError> {
        if (restocks.findRestock(restockId) != null) {
            return Err(StockAlreadyReturned(restockId))
        }
        val found = items.findItems(quantities.keys)
        return quantities
            .map { (productId, quantity) ->
                (found[productId] ?: InventoryItem.create(productId)).returnStock(quantity, restockId, at)
            }
            .combine()
            .andThen { returnEach(restockId, quantities, at) }
            // Once for the whole restock, however many products it had
            .andThen { restocks.save(StockRestocked(restockId)) }
    }

    /**
     * Takes back each product's part of [restockId], passing over one that took it back already,
     * until one refuses
     */
    private suspend fun returnEach(restockId: RestockId, quantities: Map<ProductId, Int>, at: Instant): Result<Unit, InventoryError> {
        for ((productId, quantity) in quantities) {
            val returned = changeItem(productId, StockChange.Return(quantity, restockId, at))
                .recoverIf({ error -> error is StockAlreadyReturned }) { }
            if (returned.isErr) {
                return returned
            }
        }
        return Ok(Unit)
    }

    /**
     * Holds stock for every line of [request], or for none of them. Every product is checked
     * before any is held, so a shortage names every product that's short. If another request
     * takes the stock in between, the holds already taken are given back. A holder with an open
     * reservation already is refused with [ActiveReservationExists].
     *
     * @param request what to hold, and for whom
     * @param at when it was asked for
     * @return the reservation, held, or the [InventoryError] saying why it can't be, such as
     * [InsufficientStock] naming each product that's short
     */
    suspend fun reserve(request: ReservationRequest, at: Instant): Result<Reservation, InventoryError> {
        val requested = Reservation.request(request, at)
        return reservations.save(requested).andThen { hold(request, at) }
    }

    /** Holds stock for every line of the [request] that's been recorded, or gives back any it held */
    private suspend fun hold(request: ReservationRequest, at: Instant): Result<Reservation, InventoryError> {
        val shortages = findShortages(request.lines, at)
        if (shortages.isNotEmpty()) {
            val _ = release(request.id, ReleaseReason.REQUESTED, at)
            return Err(InsufficientStock(shortages))
        }
        // Each product's stock is its own aggregate, so they're held at once, and a refusal is given
        // as the first product's, in the same order every time, so the error doesn't depend on timing
        val held = changeEach(request.lines.sortedBy { it.productId.value }) { line ->
            changeItem(line.productId, StockChange.Hold(request.id, line.quantity, request.expiresAt, at))
        }
        val refused = held.firstNotNullOfOrNull { it.getError() }
        if (refused != null) {
            val _ = release(request.id, ReleaseReason.REQUESTED, at)
            return Err(refused)
        }
        return changeReservation(request.id) { reservation -> reservation.held(at) }
    }

    /**
     * Stops a held reservation from expiring, while it's bought. One whose time has run out at
     * [at] is released, and refused as closed. So is one that a product finds has run out, which
     * happens when [at] was read just before it did, and the product has moved on since.
     *
     * @param id the reservation's ID
     * @param at when it was asked for
     * @return the reservation as it is now, or the [InventoryError] saying why it can't
     */
    suspend fun pin(id: ReservationId, at: Instant): Result<Reservation, InventoryError> {
        val reservation = reservations.findReservation(id) ?: return Err(ReservationNotFound(id))
        if (reservation.isExpiredAt(at)) {
            val _ = release(id, ReleaseReason.EXPIRED, at)
        }
        return changeReservation(id) { it.pin(at) }.andThen { pinned -> pinProducts(id, pinned, at) }
    }

    /**
     * Pins the holds of [pinned], which is [id]. If a product finds its hold has run out, the
     * reservation is released and refused as closed.
     */
    private suspend fun pinProducts(id: ReservationId, pinned: Reservation, at: Instant): Result<Reservation, InventoryError> {
        val products = pinned.productIds.sortedBy { it.value }
        val results = changeEach(products) { productId -> changeItem(productId, StockChange.Pin(id, at)) }
        val refused = products.zip(results).firstNotNullOfOrNull { (productId, result) -> result.getError()?.let { productId to it } }
            ?: return Ok(pinned)
        val (productId, error) = refused
        if (error !is ReservationClosed) {
            throw IllegalStateException("Could not pin $productId for $id: $error")
        }
        // Unpinned first, since a pinned reservation can't be released
        val _ = unpin(id)
        val _ = release(id, ReleaseReason.EXPIRED, at)
        return Err(error)
    }

    /**
     * Lets a pinned reservation expire again, still holding its stock, such as when a payment
     * didn't go through.
     *
     * @param id the reservation's ID
     * @return the reservation as it is now, or the [InventoryError] saying why it can't
     * @throws IllegalStateException if the reservation isn't pinned, which indicates a bug because
     * [pin] must succeed first
     */
    suspend fun unpin(id: ReservationId): Result<Reservation, InventoryError> {
        val at = clock()
        return changeReservation(id) { it.unpin(at) }.onOk { unpinned ->
            unpinned.productIds.forEach { productId -> val _ = changeItem(productId, StockChange.Unpin(id, at)) }
        }
    }

    /**
     * Turns a pinned reservation's holds into a sale. Does nothing if it's already committed.
     *
     * @param id the reservation's ID
     * @param at when it was sold
     * @return the reservation as it is now, or the [InventoryError] saying why it can't
     * @throws IllegalStateException if the reservation isn't pinned, which indicates a bug because
     * [pin] must succeed first
     */
    suspend fun commit(id: ReservationId, at: Instant): Result<Reservation, InventoryError> {
        val reservation = reservations.findReservation(id) ?: return Err(ReservationNotFound(id))
        // Handled before anything changes, so a released one is refused and one that's done is left alone
        return reservation.commit(at).andThen { event ->
            if (event == null) {
                Ok(reservation)
            }
            else {
                reservation.productIds.forEach { productId -> val _ = changeItem(productId, StockChange.Commit(id, at)) }
                changeReservation(id) { it.commit(at) }
            }
        }
    }

    /**
     * Gives back the reservation's stock. Releasing one that's released already gives back any
     * stock still held, in case a release stopped part way, and keeps the first reason. A pinned
     * reservation can't be released, because it may already have been paid for.
     *
     * @param id the reservation's ID
     * @param at when it was let go
     * @return the reservation as it is now, or the [InventoryError] saying why it can't
     */
    suspend fun release(id: ReservationId, at: Instant): Result<Reservation, InventoryError> =
        release(id, ReleaseReason.REQUESTED, at)

    /**
     * Brings every product into line with how far the reservation has got, which finishes a step
     * that stopped part way: a pinned reservation's holds are pinned, an active one's unpinned, and
     * a released one's released. A product whose part is already done is left as it is, and so is
     * a pinned reservation's product that has sold its hold, since a commit may be under way.
     *
     * @param id the reservation's ID
     * @param at the time
     * @return the reservation, or the [InventoryError] a product refused with
     */
    suspend fun finishStep(id: ReservationId, at: Instant): Result<Reservation, InventoryError> {
        val reservation = reservations.findReservation(id) ?: return Err(ReservationNotFound(id))
        for (productId in reservation.productIds) {
            val change = when (val status = reservation.status) {
                ReservationStatus.Pinned -> StockChange.Pin(id, at)
                ReservationStatus.Active -> StockChange.Unpin(id, at)
                is ReservationStatus.Released -> StockChange.Release(id, status.reason, at)
                // Holding finishes when it runs out, and committing records the reservation last
                ReservationStatus.Holding, ReservationStatus.Committed -> null
            }
            val refused = change?.let { changeItem(productId, it) }?.getError()
            if (refused != null && (reservation.status != ReservationStatus.Pinned || !hasSold(productId, id))) {
                return Err(refused)
            }
        }
        return Ok(reservation)
    }

    /**
     * Whether [productId] no longer holds anything for the pinned reservation [id]. A pinned
     * reservation can't be released, and a hold that runs out stays until it is, so a hold that's
     * gone was sold by a commit, which sells every product before it records the reservation. A
     * product refuses to pin a hold it doesn't have as if it had run out, so this is checked after.
     */
    private suspend fun hasSold(productId: ProductId, id: ReservationId): Boolean =
        items.findItem(productId)?.holds?.containsKey(id) == false

    /**
     * Releases the reservations that have run out, including any that stopped part way through
     * being held, a batch at a time.
     *
     * @param at the time to judge them by
     * @return how many were released
     */
    suspend fun expireReservations(at: Instant): Int {
        var expired = 0
        var after: ReservationCursor? = null
        do {
            val due = reservations.findDue(at, after, Page.SIZE)
            expired += due.items.count { reservation -> release(reservation.id, ReleaseReason.EXPIRED, at).isOk }
            after = due.next
        } while (after != null)
        return expired
    }

    /** Releases the reservation for [reason], then gives back each product's hold, under the reason it kept */
    private suspend fun release(id: ReservationId, reason: ReleaseReason, at: Instant): Result<Reservation, InventoryError> =
        changeReservation(id) { it.release(reason, at) }.onOk { released ->
            val givenBack = (released.status as? ReservationStatus.Released)?.reason ?: reason
            released.productIds.forEach { productId ->
                val _ = changeItem(productId, StockChange.Release(id, givenBack, at))
            }
        }

    /** Each line that asks for more than its product has available at [at] */
    private suspend fun findShortages(lines: List<ReservationLine>, at: Instant): List<StockShortage> {
        val found = items.findItems(lines.map { it.productId }.toSet())
        return lines.mapNotNull { line ->
            val available = found[line.productId]?.availableAt(at) ?: 0
            if (line.quantity > available) StockShortage(line.productId, line.quantity, available) else null
        }
    }

    /**
     * [change] for each of [each], all at once, since each product's stock is its own aggregate and
     * a save waits for a round trip, giving each one's result in the same order
     */
    private suspend fun <T> changeEach(each: List<T>, change: suspend (T) -> Result<Unit, InventoryError>): List<Result<Unit, InventoryError>> =
        coroutineScope { each.map { item -> async { change(item) } }.awaitAll() }

    /**
     * Handles [change] to one product and saves its event, taking turns with any other change to
     * the product. A change that makes no event saves nothing. Unpinning, selling and releasing a
     * hold can't be refused, so for those this can't fail, and their callers discard it.
     */
    private suspend fun changeItem(productId: ProductId, change: StockChange): Result<Unit, InventoryError> =
        items.change(productId, change)

    /**
     * Makes a change to one reservation with [decide] and saves it, handling it again if the
     * reservation changed in between, such as the sweep releasing it as it's pinned, and returns
     * the reservation as it is afterwards. Only a reservation's own steps and the sweep change it,
     * so this rarely happens, unlike for a product, which many reservations hold at once. It's
     * handled at most [attempts] times.
     */
    private suspend fun changeReservation(
        id: ReservationId,
        attempts: Int = MAX_ATTEMPTS,
        decide: (Reservation) -> Result<ReservationEvent?, InventoryError>
    ): Result<Reservation, InventoryError> {
        check(attempts > 0) { "$id kept changing while it was being changed" }
        val reservation = reservations.findReservation(id) ?: return Err(ReservationNotFound(id))
        return decide(reservation).andThen { event ->
            if (event == null) {
                Ok(reservation)
            }
            else {
                reservations.save(event)
                    .map { reservation.applyEvent(event) }
                    .orElse { error -> if (error is ReservationVersionConflict) changeReservation(id, attempts - 1, decide) else Err(error) }
            }
        }
    }

    private companion object {
        // Far more than a reservation's step and the sweep meeting would need
        const val MAX_ATTEMPTS = 10
    }
}
