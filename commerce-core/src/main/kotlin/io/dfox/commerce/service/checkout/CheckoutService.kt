package io.dfox.commerce.service.checkout

import com.github.michaelbull.result.*
import io.dfox.commerce.service.checkout.CheckoutServiceError.CartEmpty
import io.dfox.commerce.service.checkout.CheckoutServiceError.CartRefused
import io.dfox.commerce.service.checkout.CheckoutServiceError.InventoryRefused
import io.dfox.commerce.service.checkout.CheckoutServiceError.PaymentRefused
import io.dfox.commerce.service.checkout.CheckoutServiceError.ProductsNotFound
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
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.domain.inventory.StockLimitExceeded as RepositoryStockLimitExceeded
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.eventFlow
import io.dfox.commerce.service.findEvery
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

    suspend fun findActive(cartId: CartId): CheckoutView? =
        inventoryRepository.findActiveReservation(cartId, clock())?.let { viewOf(it) }

    /**
     * Holds stock for everything in the cart at today's prices, or returns the cart's checkout if
     * it has one. Those prices stay fixed for as long as the checkout lasts.
     */
    suspend fun start(cartId: CartId): Result<CheckoutView, CheckoutServiceError> =
        tryToStart(cartId).map { viewOf(it) }.publishError()

    /** Repeating a start returns the checkout that it started */
    private suspend fun tryToStart(cartId: CartId): Result<Reservation, CheckoutServiceError> =
        cartRepository.findCart(cartId)
            .toResultOr { CartRefused(CartNotFound(cartId)) }
            .andThen { cart ->
                val at = clock()
                val active = inventoryRepository.findActiveReservation(cartId, at)

                if (active != null) {
                    Ok(active)
                } else {
                    startNew(cart, at)
                }
            }

    /** Reserves the cart's items and then holds the cart, which has no checkout of its own yet */
    private suspend fun startNew(found: Cart, at: Instant): Result<Reservation, CheckoutServiceError> =
        releaseEndedCheckout(
            cart = found,
            cartRepository,
            inventoryRepository,
            at
        )
            .mapError(::CartRefused)
            .toErrorIf({ cart -> cart.items.isEmpty() }) { cart -> CartEmpty(cart.id) }
            .andThen { cart ->
                // Before anything is reserved, so that a missing product leaves nothing to undo
                findProducts(cart.id, cart.productIds)
                    .andThen { products -> reserveAndHold(cart, products, at) }
            }

    /** [products] holds every product in the cart, whose prices the reservation fixes */
    private suspend fun reserveAndHold(
        cart: Cart,
        products: Map<ProductId, Product>,
        at: Instant
    ): Result<Reservation, CheckoutServiceError> =
        inventoryRepository.reserve(reservationOf(cart, products, at), at).mapBoth(
            success = { reserved -> holdCart(cart, reserved, at) },
            failure = { error -> reservationRefused(cart.id, error, products) }
        )

    /** Everything in the cart, at today's prices, held until the hold runs out */
    private fun reservationOf(cart: Cart, products: Map<ProductId, Product>, at: Instant): Reservation =
        Reservation(
            id = ReservationId.random(),
            cartId = cart.id,
            cartVersion = cart.version,
            lines = cart.items.map { item ->
                ReservationLine(item.productId, item.quantity, products.getValue(item.productId).price)
            },
            expiresAt = at + holdDuration
        )

    /** Why reserving didn't start a checkout, which isn't an error if another request started one */
    private fun reservationRefused(
        cartId: CartId,
        error: InventoryError,
        products: Map<ProductId, Product>
    ): Result<Reservation, CheckoutServiceError> =
        when (error) {
            // Another request started a checkout after this one looked, and that one holds the cart
            is ActiveReservationExists -> Ok(error.existing)
            is RepositoryInsufficientStock -> Err(error.toServiceError(products))
            // Reserving only refuses for those two reasons
            is ReservationNotFound, is ReservationClosed, is ReservationInProgress, is InvalidStockQuantity,
            is RepositoryStockLimitExceeded, is StockAlreadyReturned ->
                throw IllegalStateException("Unexpected error reserving for cart $cartId: $error")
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
    ): Result<Reservation, CheckoutServiceError> =
        cart.startCheckout(reservation.id, at)
            .andThen { started -> cartRepository.save(started) }
            .map { reservation }
            .onErr { releaseOwnReservation(reservation.id, at) }
            .mapError(::CartRefused)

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
    suspend fun complete(id: ReservationId, method: PaymentMethod): Result<CheckoutView, CheckoutServiceError> =
        tryToComplete(id, method).map { viewOf(it) }.publishError()

    private suspend fun tryToComplete(
        id: ReservationId,
        method: PaymentMethod
    ): Result<Reservation, CheckoutServiceError> =
        inventoryRepository.findReservation(id)
            .toResultOr { InventoryRefused(ReservationNotFound(id)) }
            .andThen { existing ->
                // If the caller goes away part way through, finish anyway. Stopping would leave the
                // reservation completing forever, holding its stock and blocking its cart.
                withContext(NonCancellable) { completeExisting(existing, method) }
            }

    /** Only one request gets past beginCompletion, so only that one can take money for [existing] */
    private suspend fun completeExisting(
        existing: Reservation,
        method: PaymentMethod
    ): Result<Reservation, CheckoutServiceError> =
        inventoryRepository.beginCompletion(existing.id, clock()).mapBoth(
            success = { reservation -> payForProducts(reservation, method) },
            failure = { error -> completionRefused(existing, error) }
        )

    /** Nothing is taken unless every product can be found, since the order records them */
    private suspend fun payForProducts(
        reservation: Reservation,
        method: PaymentMethod
    ): Result<Reservation, CheckoutServiceError> =
        findProducts(reservation.cartId, reservation.productIds).mapBoth(
            success = { products -> pay(reservation, method, products) },
            failure = { error -> abandon(reservation, error) }
        )

    /** Why completing didn't begin, which isn't an error if the checkout has already completed */
    private fun completionRefused(
        existing: Reservation,
        error: InventoryError
    ): Result<Reservation, CheckoutServiceError> =
        if (error == ReservationClosed(ReservationStatus.Committed)) {
            Ok(existing.copy(status = ReservationStatus.Committed))
        }
        else {
            Err(InventoryRefused(error))
        }

    /**
     * The checkout's products, or every one of them that's missing. A checkout's are found before
     * any money is taken, because the order records them and nothing after the payment may fail.
     */
    private suspend fun findProducts(
        cartId: CartId,
        ids: Set<ProductId>
    ): Result<Map<ProductId, Product>, CheckoutServiceError> =
        productRepository.findEvery(ids).mapError { missing -> ProductsNotFound(cartId, missing) }

    /**
     * Takes the money before anything else changes. The checkout holds the cart, so nothing after
     * the payment can fail for a reason the shopper could cause, and no payment needs undoing.
     * Each attempt has its own key, so that after a decline the checkout can be completed with
     * another card, whereas capturing is keyed by the authorization, so it can't happen twice.
     */
    private suspend fun pay(
        reservation: Reservation,
        method: PaymentMethod,
        products: Map<ProductId, Product>
    ): Result<Reservation, CheckoutServiceError> =
        paymentProcessor
            .authorize(
                amount = reservation.total,
                method,
                reference = reservation.id.toString(),
                idempotencyKey = "${reservation.id}:authorize:${Uuid.random()}"
            )
            .andThen { authorization ->
                paymentProcessor.capture(
                    authorizationId = authorization.id,
                    idempotencyKey = "${authorization.id}:capture"
                )
            }
            .mapBoth (
                success = { capture -> Ok(finishCompletion(reservation, products, capture.id)) },
                failure = { error -> abandon(reservation, PaymentRefused(error)) }
            )

    /**
     * Nothing was taken, so the checkout carries on, still holding its stock and its cart. A hold
     * left by a failed capture is dropped by the card's issuer when it lapses.
     */
    private suspend fun abandon(
        reservation: Reservation,
        error: CheckoutServiceError
    ): Result<Reservation, CheckoutServiceError> {
        // Only this request got past beginCompletion, so the reservation is still completing
        val _ = inventoryRepository.abandonCompletion(reservation.id).getOrElse { inventoryError ->
            throw IllegalStateException("Could not abandon completing reservation ${reservation.id}: $inventoryError")
        }
        return Err(error)
    }

    /**
     * Records the sale. The checkout holds the cart, so nothing here can fail for a reason the
     * shopper could cause, and a failure is a bug. Only this checkout can get here, because
     * beginCompletion lets one request through.
     */
    private suspend fun finishCompletion(
        reservation: Reservation,
        products: Map<ProductId, Product>,
        captureId: String
    ): Reservation {
        val cart = cartRepository.findCart(reservation.cartId)
            ?: throw IllegalStateException("Cart not found: ${reservation.cartId}")

        val held = cart.heldBy(reservation.id)
            ?: throw IllegalStateException("Checkout ${reservation.id} doesn't hold cart ${cart.id}")

        cartRepository.save(held.checkOut(clock())).getOrElse { error ->
            throw IllegalStateException("Could not check out cart ${cart.id}, which only its checkout can change: $error")
        }

        orderRepository.save(placeOrder(reservation, products, captureId)).getOrElse { error ->
            throw IllegalStateException("Could not place order ${reservation.id}, whose ID only this checkout uses: $error")
        }

        return inventoryRepository.commit(reservation.id, clock()).getOrElse { error ->
            throw IllegalStateException("Could not commit reservation ${reservation.id}, which is completing: $error")
        }
    }

    /**
     * The order records each product's details as they were before the payment, so that later
     * changes don't alter it. [products] holds every one of the checkout's products, and
     * [captureId] is the payment that a refund would go back through.
     */
    private fun placeOrder(
        reservation: Reservation,
        products: Map<ProductId, Product>,
        captureId: String
    ): OrderPlaced =
        Order.place(
            id = OrderId(reservation.id.value),
            cartId = reservation.cartId,
            lines = reservation.lines.map { line ->
                val product = products.getValue(line.productId)
                OrderLine(
                    productId = line.productId,
                    sku = product.sku,
                    translations = product.translations,
                    quantity = line.quantity,
                    unitPrice = line.unitPrice
                )
            },
            captureId,
            placedAt = clock()
        )

    /** Releases the checkout's stock. Cancelling again returns its status without changing it. */
    suspend fun cancel(id: ReservationId): Result<CheckoutView, CheckoutServiceError> =
        tryToCancel(id).map { viewOf(it) }.publishError()

    private suspend fun tryToCancel(id: ReservationId): Result<Reservation, CheckoutServiceError> =
        inventoryRepository.release(id, ReleaseReason.CANCELLED, clock())
            .mapError(::InventoryRefused)
            .onOk { released -> endCartCheckout(released) }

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

    private suspend fun viewOf(reservation: Reservation): CheckoutView =
        CheckoutView(reservation, productRepository.findByIds(reservation.productIds))

    private fun <T> Result<T, CheckoutServiceError>.publishError(): Result<T, CheckoutServiceError> =
        onErr { error -> _errors.tryEmit(error) }
}
