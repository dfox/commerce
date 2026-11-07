package io.dfox.commerce.service

import com.github.michaelbull.result.*
import io.dfox.commerce.service.CheckoutServiceError.CartChanged
import io.dfox.commerce.service.CheckoutServiceError.CartEmpty
import io.dfox.commerce.service.CheckoutServiceError.CartNotFound
import io.dfox.commerce.service.CheckoutServiceError.CheckoutClosed
import io.dfox.commerce.service.CheckoutServiceError.CheckoutInProgress
import io.dfox.commerce.service.CheckoutServiceError.CheckoutNotFound
import io.dfox.commerce.service.CheckoutServiceError.InsufficientStock
import io.dfox.commerce.service.CheckoutServiceError.ReservationExpiryFailed
import io.dfox.commerce.domain.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.CartNotFound as RepositoryCartNotFound
import io.dfox.commerce.domain.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.domain.StockLimitExceeded as RepositoryStockLimitExceeded

class CheckoutService(
    private val cartRepository: CartRepository,
    private val productRepository: ProductRepository,
    private val inventoryRepository: InventoryRepository,
    private val orderRepository: OrderRepository,
    private val holdDuration: Duration = 10.minutes,
    private val clock: () -> Instant = ::now
) {
    val events: SharedFlow<InventoryEvent> = inventoryRepository.events

    val orderEvents: SharedFlow<OrderEvent> = orderRepository.events

    private val _errors = eventFlow<CheckoutServiceError>()

    val errors: SharedFlow<CheckoutServiceError> = _errors.asSharedFlow()

    private val _serviceEvents = eventFlow<CheckoutServiceEvent>()

    val serviceEvents: SharedFlow<CheckoutServiceEvent> = _serviceEvents.asSharedFlow()

    suspend fun findProductsByIds(ids: Set<Uuid>) = productRepository.findByIds(ids)

    suspend fun findActive(cartId: Uuid): Reservation? =
        inventoryRepository.findActiveReservation(cartId, clock())

    /**
     * Holds stock for everything in the cart at today's prices, or returns the cart's checkout if
     * it has one. Those prices stay fixed for as long as the checkout lasts.
     */
    suspend fun start(cartId: Uuid): Result<Reservation, CheckoutServiceError> =
        tryToStart(cartId).publishError()

    private suspend fun tryToStart(cartId: Uuid): Result<Reservation, CheckoutServiceError> {
        val cart = cartRepository.findCart(cartId)
            ?: return Err(CartNotFound(cartId))

        val at = clock()
        val active = inventoryRepository.findActiveReservation(cartId, at)
        if (active != null) {
            return Ok(active)
        }
        if (cart.items.isEmpty()) {
            return Err(CartEmpty(cartId))
        }

        val products = productRepository.findByIds(cart.items.map { it.productId }.toSet())
        val reservation = Reservation(
            Uuid.random(),
            cartId,
            cart.version,
            cart.items.map { item ->
                // A cart can only hold products that existed when they were added
                val product = products[item.productId]
                    ?: throw IllegalStateException("Product not found: ${item.productId}")
                ReservationLine(item.productId, item.quantity, product.price)
            },
            at + holdDuration
        )

        return inventoryRepository.reserve(reservation, at).orElse { error ->
            when (error) {
                // Another request started a checkout after the check above
                is ActiveReservationExists -> Ok(error.existing)
                is RepositoryInsufficientStock -> Err(error.toServiceError())
                else -> Err(error.toServiceError(cartId))
            }
        }
    }

    /**
     * Buys the checkout's items. The steps run in this order so that a failure can't lose a sale
     * or strand stock. Completing again after success returns the same result.
     */
    suspend fun complete(id: Uuid): Result<Reservation, CheckoutServiceError> =
        tryToComplete(id).publishError()

    private suspend fun tryToComplete(id: Uuid): Result<Reservation, CheckoutServiceError> {
        val existing = inventoryRepository.findReservation(id)
            ?: return Err(CheckoutNotFound(id))

        // If the caller goes away part way through, finish anyway. Stopping would leave the
        // reservation completing forever, holding its stock and blocking its cart.
        return withContext(NonCancellable) {
            inventoryRepository.beginCompletion(id, clock()).mapBoth(
                success = { reservation -> finishCompletion(reservation) },
                failure = { error ->
                    if (error == ReservationClosed(ReservationStatus.Committed)) {
                        Ok(existing.copy(status = ReservationStatus.Committed))
                    }
                    else {
                        Err(error.toServiceError(existing.cartId))
                    }
                }
            )
        }
    }

    private suspend fun finishCompletion(
        reservation: Reservation
    ): Result<Reservation, CheckoutServiceError> {
        // Payment of reservation.total would be taken here. For now, completing a checkout means
        // that it succeeded.

        // The reservation matches the cart at this version, so a conflict means the cart changed
        val checkedOut = CartCheckedOut(
            reservation.cartId,
            reservation.cartVersion + 1,
            clock(),
            reservation.id
        )

        return cartRepository.save(checkedOut).mapBoth(
            success = {
                // Only this checkout can get here, because beginCompletion lets one request through
                orderRepository.save(placeOrder(reservation)).unwrap()
                Ok(inventoryRepository.commit(reservation.id, clock()).unwrap())
            },
            failure = { error ->
                when (error) {
                    is CartVersionConflict -> {
                        val _ = inventoryRepository
                            .release(reservation.id, ReleaseReason.CART_CHANGED, clock())
                            .unwrap()
                        Err(CartChanged(reservation.cartId))
                    }
                    is RepositoryCartNotFound, is CartAlreadyExists ->
                        throw IllegalStateException("Could not check out cart: $error")
                }
            }
        )
    }

    /**
     * The order records the product's details as they are now, so that later changes don't alter
     * it. A missing product must not lose the sale at this point, so the line says what it can.
     */
    private suspend fun placeOrder(reservation: Reservation): OrderPlaced {
        val products = productRepository.findByIds(reservation.lines.map { it.productId }.toSet())
        return Order.place(
            reservation.id,
            reservation.cartId,
            reservation.lines.map { line ->
                val product = products[line.productId]
                OrderLine(
                    line.productId,
                    product?.sku.orEmpty(),
                    // An ID is always a valid name and description, so this can't fail
                    product?.translations
                        ?: ProductTranslations.default(line.productId.toString(), line.productId.toString()).unwrap(),
                    line.quantity,
                    line.unitPrice
                )
            },
            clock()
        )
    }

    /** Releases the checkout's stock. Cancelling again returns its status without changing it. */
    suspend fun cancel(id: Uuid): Result<Reservation, CheckoutServiceError> =
        tryToCancel(id).publishError()

    private suspend fun tryToCancel(id: Uuid): Result<Reservation, CheckoutServiceError> {
        val existing = inventoryRepository.findReservation(id)
            ?: return Err(CheckoutNotFound(id))

        return inventoryRepository.release(id, ReleaseReason.CANCELLED, clock())
            .mapError { error -> error.toServiceError(existing.cartId) }
    }

    /**
     * Releases the reservations that have expired. They're still checked for expiry when used, so
     * a failure is reported rather than thrown, and the next run tries again. What happened is
     * published as well as returned.
     */
    suspend fun expireReservations(): List<ServiceEvent> {
        val at = clock()
        return try {
            val expired = inventoryRepository.expireReservations(at)
            if (expired > 0) {
                val event = ReservationsExpired(at, expired)
                val _ = _serviceEvents.tryEmit(event)
                listOf(event)
            }
            else {
                emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = ReservationExpiryFailed(at, e)
            val _ = _errors.tryEmit(failed)
            listOf(failed)
        }
    }

    private fun <T> Result<T, CheckoutServiceError>.publishError(): Result<T, CheckoutServiceError> =
        onErr { error -> _errors.tryEmit(error) }

    private suspend fun RepositoryInsufficientStock.toServiceError(): InsufficientStock {
        val products = productRepository.findByIds(shortages.map { it.productId }.toSet())
        return InsufficientStock(
            shortages.map { shortage ->
                ProductShortage(
                    shortage.productId,
                    products[shortage.productId]?.translations,
                    shortage.requested,
                    shortage.available
                )
            }
        )
    }

    private fun InventoryError.toServiceError(cartId: Uuid): CheckoutServiceError =
        when (this) {
            is ReservationNotFound -> CheckoutNotFound(reservationId)
            is ReservationClosed -> CheckoutClosed(status)
            is ReservationInProgress -> CheckoutInProgress(cartId)
            is ActiveReservationExists,
            is RepositoryInsufficientStock,
            is InvalidStockQuantity,
            is RepositoryStockLimitExceeded ->
                throw IllegalStateException("Unexpected error for cart $cartId: $this")
        }
}
