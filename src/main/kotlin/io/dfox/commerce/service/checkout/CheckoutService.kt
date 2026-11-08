package io.dfox.commerce.service.checkout

import com.github.michaelbull.result.*
import io.dfox.commerce.service.checkout.CheckoutServiceError.CartChanged
import io.dfox.commerce.service.checkout.CheckoutServiceError.CartEmpty
import io.dfox.commerce.service.checkout.CheckoutServiceError.CartNotFound
import io.dfox.commerce.service.checkout.CheckoutServiceError.CheckoutClosed
import io.dfox.commerce.service.checkout.CheckoutServiceError.CheckoutInProgress
import io.dfox.commerce.service.checkout.CheckoutServiceError.CheckoutNotFound
import io.dfox.commerce.service.checkout.CheckoutServiceError.InsufficientStock
import io.dfox.commerce.service.checkout.CheckoutServiceError.InvalidPaymentMethod
import io.dfox.commerce.service.checkout.CheckoutServiceError.PaymentDeclined
import io.dfox.commerce.service.checkout.CheckoutServiceError.PaymentUnavailable
import io.dfox.commerce.service.checkout.CheckoutServiceError.ReservationExpiryFailed
import io.dfox.commerce.domain.cart.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.order.*
import io.dfox.commerce.domain.payment.*
import io.dfox.commerce.domain.product.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.cart.CartNotFound as RepositoryCartNotFound
import io.dfox.commerce.domain.cart.CheckoutInProgress as CartCheckoutInProgress
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.domain.payment.InvalidPaymentMethod as ProcessorInvalidPaymentMethod
import io.dfox.commerce.domain.payment.PaymentDeclined as ProcessorPaymentDeclined
import io.dfox.commerce.domain.payment.PaymentUnavailable as ProcessorPaymentUnavailable
import io.dfox.commerce.domain.inventory.StockLimitExceeded as RepositoryStockLimitExceeded
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.now
import io.dfox.commerce.service.cart.releaseEndedCheckout

class CheckoutService(
    private val cartRepository: CartRepository,
    private val productRepository: ProductRepository,
    private val inventoryRepository: InventoryRepository,
    private val orderRepository: OrderRepository,
    private val paymentProcessor: PaymentProcessor,
    private val holdDuration: Duration = 10.minutes,
    private val clock: () -> Instant = ::now
) {
    val events: SharedFlow<InventoryEvent> = inventoryRepository.events

    val orderEvents: SharedFlow<OrderEvent> = orderRepository.events

    val paymentEvents: SharedFlow<PaymentEvent> = paymentProcessor.events

    val paymentErrors: SharedFlow<PaymentFailed> = paymentProcessor.errors

    private val _errors = eventFlow<CheckoutServiceError>()

    val errors: SharedFlow<CheckoutServiceError> = _errors.asSharedFlow()

    private val _serviceEvents = eventFlow<CheckoutServiceEvent>()

    val serviceEvents: SharedFlow<CheckoutServiceEvent> = _serviceEvents.asSharedFlow()

    suspend fun findProductsByIds(ids: Set<ProductId>) = productRepository.findByIds(ids)

    suspend fun findActive(cartId: CartId): Reservation? =
        inventoryRepository.findActiveReservation(cartId, clock())

    /**
     * Holds stock for everything in the cart at today's prices, or returns the cart's checkout if
     * it has one. Those prices stay fixed for as long as the checkout lasts.
     */
    suspend fun start(cartId: CartId): Result<Reservation, CheckoutServiceError> =
        tryToStart(cartId).publishError()

    private suspend fun tryToStart(cartId: CartId): Result<Reservation, CheckoutServiceError> {
        val found = cartRepository.findCart(cartId)
            ?: return Err(CartNotFound(cartId))

        val at = clock()
        val active = inventoryRepository.findActiveReservation(cartId, at)
        if (active != null) {
            return Ok(active)
        }
        val cart = releaseEndedCheckout(found, cartRepository, inventoryRepository, at)
            .getOrElse { error -> return Err(error.toServiceError(cartId)) }
        if (cart.items.isEmpty()) {
            return Err(CartEmpty(cartId))
        }

        val products = productRepository.findByIds(cart.items.map { it.productId }.toSet())
        val reservation = Reservation(
            ReservationId.random(),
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

        val reserved = inventoryRepository.reserve(reservation, at).getOrElse { error ->
            return when (error) {
                // Another request started a checkout after the check above
                is ActiveReservationExists -> Ok(error.existing)
                is RepositoryInsufficientStock -> Err(error.toServiceError())
                // Reserving only refuses for those two reasons
                is ReservationNotFound, is ReservationClosed, is ReservationInProgress, is InvalidStockQuantity,
                is RepositoryStockLimitExceeded ->
                    throw IllegalStateException("Unexpected error reserving for cart $cartId: $error")
            }
        }
        return holdCart(cart, reserved, at)
    }

    /**
     * Holds the cart for the checkout, at the version the reservation was made from, so that its
     * items can't change until the checkout ends. If the cart changed in the meantime, the stock
     * goes back before any money is involved.
     */
    private suspend fun holdCart(
        cart: Cart,
        reservation: Reservation,
        at: Instant
    ): Result<Reservation, CheckoutServiceError> {
        return cart.startCheckout(reservation.id, at)
            .andThen { started -> cartRepository.save(started) }
            .map { reservation }
            .onErr { releaseOwnReservation(reservation.id, at) }
            .mapError { error -> error.toServiceError(cart.id) }
    }

    /** This request made the reservation and nothing else has seen it, so nothing can have closed it */
    private suspend fun releaseOwnReservation(id: ReservationId, at: Instant) {
        val _ = inventoryRepository.release(id, ReleaseReason.CART_CHANGED, at).getOrElse { error ->
            throw IllegalStateException("Could not release reservation $id, which this request made: $error")
        }
    }

    /**
     * Buys the checkout's items with [method]. The steps run in this order so that a failure can't
     * lose a sale, strand stock or take money for nothing. Completing again after success returns
     * the same result, and takes no more money. A payment that doesn't go through leaves the
     * checkout active, so the shopper can try again.
     */
    suspend fun complete(id: ReservationId, method: PaymentMethod): Result<Reservation, CheckoutServiceError> =
        tryToComplete(id, method).publishError()

    private suspend fun tryToComplete(id: ReservationId, method: PaymentMethod): Result<Reservation, CheckoutServiceError> {
        val existing = inventoryRepository.findReservation(id)
            ?: return Err(CheckoutNotFound(id))

        // If the caller goes away part way through, finish anyway. Stopping would leave the
        // reservation completing forever, holding its stock and blocking its cart.
        return withContext(NonCancellable) {
            inventoryRepository.beginCompletion(id, clock()).mapBoth(
                success = { reservation -> pay(reservation, method) },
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

    /**
     * Takes the money before anything else changes. The checkout holds the cart, so nothing after
     * the payment can fail for a reason the shopper could cause, and no payment needs undoing.
     * Each attempt has its own key, so that after a decline the checkout can be completed with
     * another card, whereas capturing is keyed by the authorization, so it can't happen twice.
     */
    private suspend fun pay(
        reservation: Reservation,
        method: PaymentMethod
    ): Result<Reservation, CheckoutServiceError> {
        // The processor publishes what it did, under the checkout's ID as the payment's reference
        val authorization = paymentProcessor
            .authorize(reservation.total, method, reservation.id.toString(), "${reservation.id}:authorize:${Uuid.random()}")
            .getOrElse { error -> return paymentFailed(reservation, error) }

        val _ = paymentProcessor
            .capture(authorization.id, "${authorization.id}:capture")
            .getOrElse { error -> return paymentFailed(reservation, error) }

        return Ok(finishCompletion(reservation))
    }

    /**
     * Nothing was taken, so the checkout carries on, still holding its stock and its cart. A hold
     * left by a failed capture is dropped by the card's issuer when it lapses.
     */
    private suspend fun paymentFailed(
        reservation: Reservation,
        error: PaymentError
    ): Result<Reservation, CheckoutServiceError> {
        // Only this request got past beginCompletion, so the reservation is still completing
        val _ = inventoryRepository.abandonCompletion(reservation.id).getOrElse { inventoryError ->
            throw IllegalStateException("Could not abandon completing reservation ${reservation.id}: $inventoryError")
        }
        return Err(error.toServiceError(reservation.id))
    }

    /**
     * Records the sale. The checkout holds the cart, so nothing here can fail for a reason the
     * shopper could cause, and a failure is a bug. Only this checkout can get here, because
     * beginCompletion lets one request through.
     */
    private suspend fun finishCompletion(reservation: Reservation): Reservation {
        val cart = cartRepository.findCart(reservation.cartId)
            ?: throw IllegalStateException("Cart not found: ${reservation.cartId}")
        val held = cart.heldBy(reservation.id)
            ?: throw IllegalStateException("Checkout ${reservation.id} doesn't hold cart ${cart.id}")
        cartRepository.save(held.checkOut(clock())).getOrElse { error ->
            throw IllegalStateException("Could not check out cart ${cart.id}, which only its checkout can change: $error")
        }
        orderRepository.save(placeOrder(reservation)).getOrElse { error ->
            throw IllegalStateException("Could not place order ${reservation.id}, whose ID only this checkout uses: $error")
        }
        return inventoryRepository.commit(reservation.id, clock()).getOrElse { error ->
            throw IllegalStateException("Could not commit reservation ${reservation.id}, which is completing: $error")
        }
    }

    /**
     * The order records the product's details as they are now, so that later changes don't alter
     * it. A missing product must not lose the sale at this point, so the line says what it can.
     */
    private suspend fun placeOrder(reservation: Reservation): OrderPlaced {
        val products = productRepository.findByIds(reservation.lines.map { it.productId }.toSet())
        return Order.place(
            OrderId(reservation.id.value),
            reservation.cartId,
            reservation.lines.map { line ->
                val product = products[line.productId]
                OrderLine(
                    line.productId,
                    product?.sku.orEmpty(),
                    product?.translations ?: ProductTranslations.forMissingProduct(line.productId),
                    line.quantity,
                    line.unitPrice
                )
            },
            clock()
        )
    }

    /** Releases the checkout's stock. Cancelling again returns its status without changing it. */
    suspend fun cancel(id: ReservationId): Result<Reservation, CheckoutServiceError> =
        tryToCancel(id).publishError()

    private suspend fun tryToCancel(id: ReservationId): Result<Reservation, CheckoutServiceError> {
        val existing = inventoryRepository.findReservation(id)
            ?: return Err(CheckoutNotFound(id))

        return inventoryRepository.release(id, ReleaseReason.CANCELLED, clock())
            .mapError { error -> error.toServiceError(existing.cartId) }
            .onOk { released -> endCartCheckout(released) }
    }

    /**
     * Lets the cart change again now that its checkout is over. If something else ended it first,
     * such as a cart change after the checkout expired, there's nothing left to do.
     */
    private suspend fun endCartCheckout(reservation: Reservation) {
        val held = cartRepository.findCart(reservation.cartId)?.heldBy(reservation.id) ?: return
        // Only another ending can change a held cart, so a conflict means that it has already ended
        val _ = cartRepository.save(held.endCheckout(clock()))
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

    private fun CartError.toServiceError(cartId: CartId): CheckoutServiceError =
        when (this) {
            is CartCheckoutInProgress -> CheckoutInProgress(cartId)
            is CartVersionConflict -> CartChanged(cartId)
            is RepositoryCartNotFound -> CartNotFound(cartId)
            is CartAlreadyExists, is InvalidQuantity, is QuantityLimitExceeded, is ItemNotInCart ->
                throw IllegalStateException("Unexpected error for cart $cartId: $this")
        }

    private fun PaymentError.toServiceError(checkoutId: ReservationId): CheckoutServiceError =
        when (this) {
            is ProcessorPaymentDeclined -> PaymentDeclined(checkoutId, reason)
            is ProcessorInvalidPaymentMethod -> InvalidPaymentMethod(checkoutId, token)
            ProcessorPaymentUnavailable -> PaymentUnavailable(checkoutId)
            is AuthorizationNotFound, is AuthorizationClosed ->
                throw IllegalStateException("Unexpected payment error for checkout $checkoutId: $this")
        }

    private fun InventoryError.toServiceError(cartId: CartId): CheckoutServiceError =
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
