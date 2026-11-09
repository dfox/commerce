package io.dfox.commerce.service.sales.checkout

import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.*
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CartEmpty
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CartRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutExpiryFailed
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutStarting
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.PaymentRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.ProductsNotFound
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.domain.inventory.published.*
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.domain.payments.*
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.*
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
import io.dfox.commerce.service.sales.cart.releaseEndedCheckout

/**
 * Takes a cart through checkout. The checkout decides what can happen, such as whether it can
 * still be paid for, and the others follow it: the cart is held so that its items can't change,
 * and inventory holds the stock under a reservation.
 */
class CheckoutService(
    private val cartRepository: CartRepository,
    private val productRepository: ProductRepository,
    private val inventoryRepository: InventoryRepository,
    private val checkoutRepository: CheckoutRepository,
    private val orderRepository: OrderRepository,
    private val paymentProcessor: PaymentProcessor,
    private val holdDuration: Duration = 10.minutes,
    private val clock: () -> Instant = ::now
) {
    val events: SharedFlow<InventoryEvent> = inventoryRepository.events

    val checkoutEvents: SharedFlow<CheckoutEvent> = checkoutRepository.events

    val orderEvents: SharedFlow<OrderEvent> = orderRepository.events

    val paymentEvents: SharedFlow<PaymentEvent> = paymentProcessor.events

    val paymentErrors: SharedFlow<PaymentFailed> = paymentProcessor.errors

    private val _errors = eventFlow<CheckoutServiceError>()

    val errors: SharedFlow<CheckoutServiceError> = _errors.asSharedFlow()

    private val _serviceEvents = eventFlow<CheckoutServiceEvent>()

    val serviceEvents: SharedFlow<CheckoutServiceEvent> = _serviceEvents.asSharedFlow()

    suspend fun findActive(cartId: CartId): CheckoutView? =
        findOpen(cartId, clock())?.let { viewOf(it) }

    /**
     * Holds stock for everything in the cart at today's prices, or returns the cart's checkout if
     * it has one. Those prices stay fixed for as long as the checkout lasts.
     */
    suspend fun start(cartId: CartId): Result<CheckoutView, CheckoutServiceError> =
        tryToStart(cartId).map { viewOf(it) }.publishError()

    /** The cart's checkout that is active or completing, leaving out one that's due to expire */
    private suspend fun findOpen(cartId: CartId, at: Instant): Checkout? =
        checkoutRepository.findOpen(cartId)?.takeUnless { it.isExpiredAt(at) }

    /** Repeating a start returns the checkout that it started */
    private suspend fun tryToStart(cartId: CartId): Result<Checkout, CheckoutServiceError> =
        cartRepository.findCart(cartId)
            .toResultOr { CartRefused(CartNotFound(cartId)) }
            .andThen { cart ->
                val at = clock()
                findOpen(cartId, at)?.let { Ok(it) } ?: startNew(cart, at)
            }

    /** Reserves the cart's items, records the checkout, and then holds the cart */
    private suspend fun startNew(found: Cart, at: Instant): Result<Checkout, CheckoutServiceError> =
        releaseEndedCheckout(
            cart = found,
            cartRepository,
            checkoutRepository,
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

    /**
     * The cart is the reservation's holder, and inventory lets a holder have one open reservation,
     * so two requests can't both hold stock for the same cart. [products] holds every product in
     * the cart, whose prices the checkout fixes.
     */
    private suspend fun reserveAndHold(
        cart: Cart,
        products: Map<ProductId, Product>,
        at: Instant
    ): Result<Checkout, CheckoutServiceError> {
        val reservation = Reservation(
            id = ReservationId.random(),
            holder = cart.id.toString(),
            lines = cart.items.map { item -> ReservationLine(item.productId, item.quantity) },
            expiresAt = at + holdDuration
        )
        return inventoryRepository.reserve(reservation, at).mapBoth(
            success = { reserved -> recordAndHold(cart, reserved, products, at) },
            failure = { error -> reservationRefused(cart.id, error, products) }
        )
    }

    /** Why reserving didn't start a checkout, which isn't an error if another request started one */
    private suspend fun reservationRefused(
        cartId: CartId,
        error: InventoryError,
        products: Map<ProductId, Product>
    ): Result<Checkout, CheckoutServiceError> =
        when (error) {
            // Another request reserved first, and has recorded its checkout unless it's part way
            is ActiveReservationExists ->
                checkoutRepository.findOpen(cartId)?.let { Ok(it) } ?: Err(CheckoutStarting(cartId))
            is RepositoryInsufficientStock -> Err(error.toServiceError(products))
            // Reserving only refuses for those two reasons
            is ReservationNotFound, is ReservationClosed, is ReservationPinned, is InvalidStockQuantity,
            is RepositoryStockLimitExceeded, is StockAlreadyReturned ->
                throw IllegalStateException("Unexpected error reserving for cart $cartId: $error")
        }

    /**
     * Records the checkout with today's prices, then holds the cart at the version it was read
     * at, so that its items can't change until the checkout ends. If the cart changed in the
     * meantime, the checkout ends and the stock goes back, before any money is involved.
     */
    private suspend fun recordAndHold(
        cart: Cart,
        reservation: Reservation,
        products: Map<ProductId, Product>,
        at: Instant
    ): Result<Checkout, CheckoutServiceError> {
        val started = Checkout.create(
            id = CheckoutId.random(),
            cartId = cart.id,
            cartVersion = cart.version,
            reservationId = reservation.id,
            lines = cart.items.map { item ->
                CheckoutLine(item.productId, item.quantity, unitPrice = products.getValue(item.productId).price)
            },
            expiresAt = reservation.expiresAt,
            at
        )
        checkoutRepository.save(started).getOrElse { error ->
            throw IllegalStateException("Could not save new checkout ${started.checkoutId}: $error")
        }
        val checkout = Checkout.applyStarted(started)
        return cart.startCheckout(checkout.id, at)
            .andThen { held -> cartRepository.save(held) }
            .map { checkout }
            .onErr { endOwnCheckout(checkout, at) }
            .mapError(::CartRefused)
    }

    /** This request started the checkout and nothing else has seen it, so nothing can have changed it */
    private suspend fun endOwnCheckout(checkout: Checkout, at: Instant) {
        val ended = checkout.endForCartChange(at).getOrElse { error ->
            throw IllegalStateException("Could not end checkout ${checkout.id}, which this request started: $error")
        }
        val _ = save(checkout, ended)
        val _ = inventoryRepository.release(checkout.reservationId, at).getOrElse { error ->
            throw IllegalStateException("Could not release reservation ${checkout.reservationId}, which this request made: $error")
        }
    }

    /**
     * Buys the checkout's items with [method]. The steps run in this order so that a failure can't
     * lose a sale, strand stock or take money for nothing. Completing again after success returns
     * the same result, and takes no more money. A payment that doesn't go through leaves the
     * checkout active, so the shopper can try again.
     */
    suspend fun complete(id: CheckoutId, method: PaymentMethod): Result<CheckoutView, CheckoutServiceError> =
        tryToComplete(id, method).map { viewOf(it) }.publishError()

    private suspend fun tryToComplete(
        id: CheckoutId,
        method: PaymentMethod
    ): Result<Checkout, CheckoutServiceError> =
        findCheckout(id)
            .andThen { existing ->
                // If the caller goes away part way through, finish anyway. Stopping would leave the
                // checkout completing forever, holding its stock and blocking its cart.
                withContext(NonCancellable) { completeExisting(existing, method) }
            }

    /**
     * Only one request can record that paying began, because that changes the checkout's version,
     * so only that one can take money for it. A completed checkout is returned as it is.
     */
    private suspend fun completeExisting(
        existing: Checkout,
        method: PaymentMethod
    ): Result<Checkout, CheckoutServiceError> {
        if (existing.status == CheckoutStatus.Completed) {
            return Ok(existing)
        }
        val at = clock()
        if (existing.isExpiredAt(at)) {
            expireAndRelease(existing, at)
        }
        return change(existing) { it.beginCompletion(at) }
            .andThen { completing -> pinStock(completing, at) }
            .andThen { completing -> payForProducts(completing, method) }
    }

    /**
     * Stops the stock expiring while it's paid for. The checkout wasn't due to expire when paying
     * began, but the sweep may have released its stock in the moment since, which ends this
     * attempt as if it had expired.
     */
    private suspend fun pinStock(completing: Checkout, at: Instant): Result<Checkout, CheckoutServiceError> =
        inventoryRepository.pin(completing.reservationId, at).mapBoth(
            success = { Ok(completing) },
            failure = { error ->
                if (error !is ReservationClosed) {
                    throw IllegalStateException("Could not pin ${completing.reservationId} for checkout ${completing.id}: $error")
                }
                val _ = abandonCompletion(completing)
                Err(CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))))
            }
        )

    /** Nothing is taken unless every product can be found, since the order records them */
    private suspend fun payForProducts(
        checkout: Checkout,
        method: PaymentMethod
    ): Result<Checkout, CheckoutServiceError> =
        findProducts(checkout.cartId, checkout.productIds).mapBoth(
            success = { products -> pay(checkout, method, products) },
            failure = { error -> abandon(checkout, error) }
        )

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
        checkout: Checkout,
        method: PaymentMethod,
        products: Map<ProductId, Product>
    ): Result<Checkout, CheckoutServiceError> =
        paymentProcessor
            .authorize(
                amount = checkout.total,
                method = method,
                reference = checkout.id.toString(),
                idempotencyKey = "${checkout.id}:authorize:${Uuid.random()}"
            )
            .andThen { authorization ->
                paymentProcessor.capture(
                    authorizationId = authorization.id,
                    idempotencyKey = "${authorization.id}:capture"
                )
            }
            .mapBoth (
                success = { capture -> Ok(finishCompletion(checkout, products, capture.id)) },
                failure = { error -> abandon(checkout, PaymentRefused(error)) }
            )

    /**
     * Nothing was taken, so the checkout carries on, still holding its stock and its cart. A hold
     * left by a failed capture is dropped by the card's issuer when it lapses.
     */
    private suspend fun abandon(
        checkout: Checkout,
        error: CheckoutServiceError
    ): Result<Checkout, CheckoutServiceError> {
        val _ = inventoryRepository.unpin(checkout.reservationId).getOrElse { inventoryError ->
            throw IllegalStateException("Could not unpin ${checkout.reservationId} for checkout ${checkout.id}: $inventoryError")
        }
        val _ = abandonCompletion(checkout)
        return Err(error)
    }

    /** Only the request that began paying for [checkout] gets here, so nothing else can change it */
    private suspend fun abandonCompletion(checkout: Checkout): Checkout =
        save(checkout, paying(checkout).abandon(clock()))

    /**
     * Records the sale. The checkout holds the cart, so nothing here can fail for a reason the
     * shopper could cause, and a failure is a bug. Only one request can get here for a checkout,
     * because only one can begin paying for it.
     */
    private suspend fun finishCompletion(
        checkout: Checkout,
        products: Map<ProductId, Product>,
        captureId: String
    ): Checkout {
        val cart = cartRepository.findCart(checkout.cartId)
            ?: throw IllegalStateException("Cart not found: ${checkout.cartId}")

        val held = cart.heldBy(checkout.id)
            ?: throw IllegalStateException("Checkout ${checkout.id} doesn't hold cart ${cart.id}")

        cartRepository.save(held.checkOut(clock())).getOrElse { error ->
            throw IllegalStateException("Could not check out cart ${cart.id}, which only its checkout can change: $error")
        }

        orderRepository.save(placeOrder(checkout, products, captureId)).getOrElse { error ->
            throw IllegalStateException("Could not place order ${checkout.id}, whose ID only this checkout uses: $error")
        }

        // Completing publishes CheckoutPaid, and inventory sells the pinned stock when it hears of
        // it, so the stock shows as held for a moment after the sale
        return save(checkout, paying(checkout).complete(clock()))
    }

    private fun paying(checkout: Checkout): Checkout.CompletingCheckout =
        checkout.completing ?: throw IllegalStateException("Checkout ${checkout.id} isn't being paid for")

    /**
     * The order records each product's details as they were before the payment, so that later
     * changes don't alter it. Its ID is the checkout's. [products] holds every one of the
     * checkout's products, and [captureId] is the payment that a refund would go back through.
     */
    private fun placeOrder(
        checkout: Checkout,
        products: Map<ProductId, Product>,
        captureId: String
    ): OrderPlaced =
        Order.place(
            id = OrderId(checkout.id.value),
            cartId = checkout.cartId,
            lines = checkout.lines.map { line ->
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

    /**
     * Ends the checkout and returns its stock. Cancelling again returns its status without
     * changing it, and cancelling one that was already due to expire records that it expired.
     */
    suspend fun cancel(id: CheckoutId): Result<CheckoutView, CheckoutServiceError> =
        tryToCancel(id).map { viewOf(it) }.publishError()

    private suspend fun tryToCancel(id: CheckoutId): Result<Checkout, CheckoutServiceError> =
        findCheckout(id).andThen { existing ->
            if (existing.status is CheckoutStatus.Ended) {
                Ok(existing)
            }
            else {
                val at = clock()
                change(existing) { it.cancel(at) }.onOk { ended -> releaseStockAndCart(ended, at) }
            }
        }

    /**
     * Lets the stock and the cart go now that the checkout has ended. If something else let the
     * cart go first, such as a cart change after the checkout expired, there's nothing left to do.
     */
    private suspend fun releaseStockAndCart(checkout: Checkout, at: Instant) {
        // Releasing again does nothing, and an ended checkout never pinned or sold its stock
        val _ = inventoryRepository.release(checkout.reservationId, at).getOrElse { error ->
            throw IllegalStateException("Could not release ${checkout.reservationId} for ended checkout ${checkout.id}: $error")
        }
        val held = cartRepository.findCart(checkout.cartId)?.heldBy(checkout.id) ?: return
        // Only another ending can change a held cart, so a conflict means that it has already ended
        val _ = cartRepository.save(held.endCheckout(at))
    }

    /**
     * Records the checkouts that have expired, and releases expired stock. Checkouts are still
     * checked for expiry when used, so a failure is reported rather than thrown, and the next run
     * tries again. What happened is published as well as returned.
     */
    suspend fun expireReservations(): List<ServiceEvent> {
        val at = clock()
        return try {
            val _ = inventoryRepository.expireReservations(at)
            val expired = checkoutRepository.findDue(at).count { checkout -> expire(checkout, at) }
            if (expired > 0) {
                val event = CheckoutsExpired(at, expired)
                val _ = _serviceEvents.tryEmit(event)
                listOf(event)
            }
            else {
                emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = CheckoutExpiryFailed(at, e)
            val _ = _errors.tryEmit(failed)
            listOf(failed)
        }
    }

    /**
     * Records that a due checkout expired and returns its stock, rather than leaving both for the
     * sweep. If another request changed the checkout first, its stock is left to that request.
     */
    private suspend fun expireAndRelease(checkout: Checkout, at: Instant) {
        if (expire(checkout, at)) {
            val _ = inventoryRepository.release(checkout.reservationId, at).getOrElse { error ->
                throw IllegalStateException("Could not release ${checkout.reservationId} for expired checkout ${checkout.id}: $error")
            }
        }
    }

    /**
     * Whether the checkout was recorded as expired. Another request may have changed it first,
     * such as by beginning to pay for it, which leaves it to that request.
     */
    private suspend fun expire(checkout: Checkout, at: Instant): Boolean =
        checkout.expire(at)
            .andThen { expired -> checkoutRepository.save(expired) }
            .isOk

    private suspend fun findCheckout(id: CheckoutId): Result<Checkout, CheckoutServiceError> =
        checkoutRepository.findById(id).toResultOr { CheckoutRefused(CheckoutNotFound(id)) }

    /**
     * Saves what [decide] returns. If another request changed the checkout first, it decides again
     * from the latest, which reports why the change can't happen now, such as it being paid for.
     */
    private suspend fun change(
        checkout: Checkout,
        decide: (Checkout) -> Result<CheckoutEvent, CheckoutError>
    ): Result<Checkout, CheckoutServiceError> =
        decide(checkout)
            .andThen { event -> checkoutRepository.save(event).map { checkout.applyEvent(event) } }
            .mapError { error -> CheckoutRefused(refusalAfter(error, checkout, decide)) }

    /** Why the change can't happen, which for a conflict is what the latest checkout says */
    private suspend fun refusalAfter(
        error: CheckoutError,
        checkout: Checkout,
        decide: (Checkout) -> Result<CheckoutEvent, CheckoutError>
    ): CheckoutError {
        if (error !is CheckoutVersionConflict) {
            return error
        }
        val latest = checkoutRepository.findById(checkout.id) ?: return error
        return decide(latest).getError() ?: error
    }

    /** Saves a change that only this request can make, so a refusal is a bug */
    private suspend fun save(checkout: Checkout, event: CheckoutEvent): Checkout {
        checkoutRepository.save(event).getOrElse { error ->
            throw IllegalStateException("Could not save ${event::class.simpleName} for checkout ${checkout.id}: $error")
        }
        return checkout.applyEvent(event)
    }

    private suspend fun viewOf(checkout: Checkout): CheckoutView =
        CheckoutView(checkout, productRepository.findByIds(checkout.productIds))

    private fun <T> Result<T, CheckoutServiceError>.publishError(): Result<T, CheckoutServiceError> =
        onErr { error -> _errors.tryEmit(error) }
}
