package io.dfox.commerce.service.sales.checkout

import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.async
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import com.github.michaelbull.result.*
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CartEmpty
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CartRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutExpiryFailed
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CompletionRecoveryFailed
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.NoCart
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.CheckoutStarting
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.PaidCheckoutNotCompleting
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.PaymentRefused
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError.ProductsNotFound
import io.dfox.commerce.domain.sales.cart.*
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.sales.checkout.*
import io.dfox.commerce.domain.inventory.*
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.domain.inventory.published.*
import io.dfox.commerce.domain.sales.order.*
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperRepository
import io.dfox.commerce.domain.payments.*
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.*
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import kotlin.uuid.Uuid
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock
import io.dfox.commerce.domain.inventory.StockLimitExceeded as RepositoryStockLimitExceeded
import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.findEvery
import io.dfox.commerce.service.now

/**
 * Takes a cart through checkout. The checkout decides what can happen, such as whether it can
 * still be paid for, and the others follow it: the cart is held so that its items can't change,
 * and inventory holds the stock under a reservation.
 *
 * Once the money is taken, the sale is finished by whichever gets there first: the request that
 * paid, or the processor's webhook saying the money was captured, which [handle] hears of. Each
 * step of finishing is left alone if it's done already, so both can run at once, and a request
 * that stops after paying is finished from the webhook rather than waiting for recovery.
 *
 * @param cartRepository where carts are saved
 * @param shopperRepository the shoppers, through whom each request finds its cart, and which
 * checkouts are its own
 * @param productRepository the catalog's products, whose prices a checkout fixes
 * @param inventory the stock a checkout holds
 * @param checkoutRepository where checkouts are saved
 * @param orderRepository where the orders a checkout places are saved
 * @param paymentProcessor what takes the shopper's money
 * @param holdDuration how long a checkout holds its stock before it expires
 * @param serviceLog where errors and events are reported
 * @param clock the time, which tests set
 */
class CheckoutService(
    private val cartRepository: CartRepository,
    private val shopperRepository: ShopperRepository,
    private val productRepository: ProductRepository,
    private val inventory: Inventory,
    private val checkoutRepository: CheckoutRepository,
    private val orderRepository: OrderRepository,
    private val paymentProcessor: PaymentProcessor,
    private val holdDuration: Duration = 10.minutes,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * The checkout of a shopper's cart that is active or completing, or null if it has none. A
     * shopper with no cart is refused, so it can be told apart from a cart with no checkout.
     *
     * @param shopperId the shopper
     * @return the checkout, or null if their cart has none open, or a [CheckoutServiceError] such as
     * [CheckoutServiceError.NoCart]
     */
    suspend fun findActive(shopperId: ShopperId): Result<CheckoutView?, CheckoutServiceError> =
        findCartOf(shopperId)
            .map { cart -> findOpen(cart.id, clock())?.let { viewOf(it) } }
            .publishError()

    /**
     * Holds stock for everything in a shopper's cart at today's prices, or returns the cart's
     * checkout if it has one. Those prices stay fixed for as long as the checkout lasts.
     *
     * @param shopperId the shopper
     * @return the checkout, or a [CheckoutServiceError] saying why it can't start, such as
     * [CheckoutServiceError.InsufficientStock] naming each product that's short
     */
    suspend fun start(shopperId: ShopperId): Result<CheckoutView, CheckoutServiceError> =
        findCartOf(shopperId).andThen { cart -> tryToStart(cart) }.map { viewOf(it) }.publishError()

    /** The shopper's cart, or [NoCart] if they have none, or it expired, or it moved to an account they signed in to */
    private suspend fun findCartOf(shopperId: ShopperId): Result<Cart, CheckoutServiceError> =
        shopperRepository.findShopper(shopperId)
            ?.let { shopper -> cartRepository.findCart(shopper.cartId) }
            ?.takeIf { cart -> cart.owner == shopperId }
            .toResultOr { NoCart(shopperId) }

    /**
     * The checkout with [id], if its cart is the shopper's, which it stays when the cart moves to
     * the account they signed in to, even while it waits to be merged. Any other is refused as not
     * found, so a shopper can't learn which checkouts exist.
     */
    private suspend fun findOwnCheckout(shopperId: ShopperId, id: CheckoutId): Result<Checkout, CheckoutServiceError> =
        findCheckout(id).andThen { checkout ->
            if (cartRepository.findCart(checkout.cartId)?.owner == shopperId) {
                Ok(checkout)
            }
            else {
                Err(CheckoutRefused(CheckoutNotFound(id)))
            }
        }

    /** The cart's checkout that is active or completing, leaving out one that's due to expire */
    private suspend fun findOpen(cartId: CartId, at: Instant): Checkout? =
        checkoutRepository.findOpen(cartId)?.takeUnless { it.isExpiredAt(at) }

    /**
     * Repeating a start returns the checkout that it started. One that a stopped request left
     * without holding its cart, and that had to end because the cart changed, is replaced.
     */
    private suspend fun tryToStart(cart: Cart): Result<Checkout, CheckoutServiceError> {
        val at = clock()
        return findOpen(cart.id, at)
            ?.let { open ->
                holdIfStranded(open, at).andThen { checkout ->
                    if (checkout.status is CheckoutStatus.Ended) {
                        startNew(cart, at)
                    } else {
                        Ok(checkout)
                    }
                }
            }
            ?: startNew(cart, at)
    }

    /**
     * [checkout], once it holds its cart. A request that stops between recording a checkout and
     * holding its cart leaves one whose cart can still change, which mustn't be paid for. If its
     * reservation was asked for in the last [STRANDED_AFTER], the request may still be holding the
     * cart, so the caller is asked to try again. Otherwise the request stopped, and the checkout
     * holds the cart now if the cart is still at the version it recorded, or else ends, giving its
     * stock back, since its lines no longer match the cart. One that's due to expire is left to expire.
     */
    private suspend fun holdIfStranded(checkout: Checkout, at: Instant): Result<Checkout, CheckoutServiceError> {
        if (checkout.status != CheckoutStatus.Active || checkout.isExpiredAt(at)) {
            return Ok(checkout)
        }

        val cart = cartRepository.findCart(checkout.cartId)
            ?: throw IllegalStateException("Cart ${checkout.cartId} of checkout ${checkout.id} is missing")

        if (cart.heldBy(checkout.id) != null) {
            return Ok(checkout)
        }

        val reservation = inventory.findReservation(checkout.reservationId)
            ?: throw IllegalStateException("Reservation ${checkout.reservationId} of checkout ${checkout.id} is missing")

        if (reservation.requestedAt > at - STRANDED_AFTER) {
            return Err(CheckoutStarting(cart.id))
        }

        return if (cart.version == checkout.cartVersion && holdCart(cart, checkout, at)) {
            Ok(checkout)
        }
        else {
            endStranded(checkout, at)
        }
    }

    /** Whether [cart] holds [checkout] now: once it's saved, or if another request held it first */
    private suspend fun holdCart(cart: Cart, checkout: Checkout, at: Instant): Boolean =
        cart.startCheckout(checkout.id, at)
            .andThen { held -> cartRepository.save(held) }
            .isOk || cartRepository.findCart(cart.id)?.heldBy(checkout.id) != null

    /**
     * Ends a checkout whose cart changed while a stopped request left it unheld, and gives its
     * stock back. Another request may have changed it first, which is why it can't end.
     */
    private suspend fun endStranded(
        checkout: Checkout,
        at: Instant
    ): Result<Checkout, CheckoutServiceError> =
        change(checkout) { it.endForCartChange(at) }.onOk { ended ->
            inventory.release(ended.reservationId, at).onErr { error ->
                throw IllegalStateException(
                    "Could not release ${ended.reservationId} for checkout ${ended.id}, which ended: $error"
                )
            }
        }

    /** Reserves the cart's items, records the checkout, and then holds the cart */
    private suspend fun startNew(found: Cart, at: Instant): Result<Checkout, CheckoutServiceError> =
        releaseEndedCheckout(
            cart = found,
            cartRepository,
            checkoutRepository,
            inventory,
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
        val request = ReservationRequest(
            id = inventory.newReservationId(holder = cart.id.toString()),
            holder = cart.id.toString(),
            lines = cart.items.map { item -> ReservationLine(item.productId, item.quantity) },
            expiresAt = at + holdDuration
        )
        return inventory.reserve(request, at).mapBoth(
            success = { reserved -> recordAndHold(cart, reserved, products, at) },
            failure = { error -> reservationRefused(cart, error, products, at) }
        )
    }

    /** Why reserving didn't start a checkout, which isn't an error if another request started one */
    private suspend fun reservationRefused(
        cart: Cart,
        error: InventoryError,
        products: Map<ProductId, Product>,
        at: Instant
    ): Result<Checkout, CheckoutServiceError> =
        when (error) {
            // Another request reserved first, and has recorded its checkout unless it's part way,
            // or stopped part way
            is ActiveReservationExists ->
                checkoutRepository.findOpen(cart.id)?.let { Ok(it) }
                    ?: replaceIfStranded(cart, error.existing, products, at)
            is RepositoryInsufficientStock -> Err(error.toServiceError(products))
            // Reserving only refuses for those two reasons
            is ReservationNotFound, is ReservationClosed, is ReservationBeingBought, is InvalidStockQuantity,
            is RepositoryStockLimitExceeded, is StockAlreadyReturned, is ReservationAlreadyExists,
            is ReservationVersionConflict ->
                throw IllegalStateException("Unexpected error reserving for cart ${cart.id}: $error")
        }

    /**
     * The cart's open reservation has no checkout. One asked for in the last [STRANDED_AFTER]
     * belongs to a request that's still starting a checkout, so the caller is asked to try again.
     * An older one was left by a request that stopped between reserving and recording its
     * checkout, so it's released, which gives its stock back, and the cart reserves again.
     */
    private suspend fun replaceIfStranded(
        cart: Cart,
        reservation: Reservation,
        products: Map<ProductId, Product>,
        at: Instant
    ): Result<Checkout, CheckoutServiceError> {
        if (reservation.requestedAt > at - STRANDED_AFTER) {
            return Err(CheckoutStarting(cart.id))
        }
        inventory.release(reservation.id, at).onErr { error ->
            throw IllegalStateException("Could not release ${reservation.id}, which no checkout holds: $error")
        }
        return reserveAndHold(cart, products, at)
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
            id = checkoutRepository.newId(cart.id),
            cartId = cart.id,
            cartVersion = cart.version,
            reservationId = reservation.id,
            lines = cart.items.map { item ->
                CheckoutLine(
                    productId = item.productId,
                    quantity = item.quantity,
                    unitPrice = products.getValue(item.productId).price
                )
            },
            expiresAt = reservation.expiresAt,
            at
        )
        checkoutRepository.save(started).onErr { error ->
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
        val ended = checkout.endForCartChange(at).getOrThrow { error ->
            IllegalStateException("Could not end checkout ${checkout.id}, which this request started: $error")
        }
        val _ = save(checkout, ended)
        inventory.release(checkout.reservationId, at).onErr { error ->
            throw IllegalStateException("Could not release reservation ${checkout.reservationId}, which this request made: $error")
        }
    }

    /**
     * Buys the checkout's items with [method]. The steps run in this order so that a failure can't
     * lose a sale, strand stock or take money for nothing. Completing again after success returns
     * the same result, and takes no more money. A payment that doesn't go through leaves the
     * checkout active, so the shopper can try again.
     *
     * @param shopperId the shopper, whose cart's checkout it must be
     * @param id the checkout
     * @param method how the shopper pays
     * @return the completed checkout, or a [CheckoutServiceError] saying why it couldn't be paid
     * for, such as [CheckoutServiceError.PaymentRefused] for a declined card
     */
    suspend fun complete(
        shopperId: ShopperId,
        id: CheckoutId,
        method: PaymentMethod
    ): Result<CheckoutView, CheckoutServiceError> =
        tryToComplete(shopperId, id, method).map { viewOf(it) }.publishError()

    /** Completes the checkout, carrying on if the caller goes away */
    private suspend fun tryToComplete(
        shopperId: ShopperId,
        id: CheckoutId,
        method: PaymentMethod
    ): Result<Checkout, CheckoutServiceError> =
        findOwnCheckout(shopperId, id)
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
        return holdIfStranded(existing, at)
            .andThen { held -> change(held) { it.beginCompletion(at) } }
            .andThen { completing -> pinStock(completing, at) }
            .andThen { completing -> payForProducts(completing, method) }
    }

    /**
     * Stops the stock expiring while it's paid for. The checkout wasn't due to expire when paying
     * began, but its stock may have run out in the moment since, and been released by the sweep or
     * given to another hold, which ends this attempt as if it had expired.
     */
    private suspend fun pinStock(completing: Checkout, at: Instant): Result<Checkout, CheckoutServiceError> =
        inventory.pin(completing.reservationId, at).mapBoth(
            success = { Ok(completing) },
            failure = { error ->
                if (error !is ReservationClosed) {
                    throw IllegalStateException(
                        "Could not pin ${completing.reservationId} for checkout ${completing.id}: $error"
                    )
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
        productRepository.findEvery(ids)
            .mapError { missing -> ProductsNotFound(cartId, missing) }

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
                failure = { error -> settle(checkout, PaymentRefused(error)) }
            )

    /**
     * A payment that failed may have got further than its answer said, such as an authorization or
     * a capture whose answer was lost, so the processor is asked what happened, as recovery does.
     * Money that was taken finishes the sale. Otherwise any hold left on the card is voided and the
     * checkout carries on. If the processor can't say, the checkout stays completing, still
     * holding its stock and cart, until recovery settles it, so no money is forgotten.
     */
    private suspend fun settle(
        checkout: Checkout,
        error: CheckoutServiceError
    ): Result<Checkout, CheckoutServiceError> =
        when (recover(checkout, clock())) {
            Recovered.COMPLETED ->
                Ok(checkoutRepository.findById(checkout.id) ?: throw IllegalStateException("Completed checkout ${checkout.id} is missing"))
            Recovered.ABANDONED, null -> Err(error)
        }

    /** No payment was tried, so nothing was taken, and the checkout carries on, still holding its stock and its cart */
    private suspend fun abandon(
        checkout: Checkout,
        error: CheckoutServiceError
    ): Result<Checkout, CheckoutServiceError> {
        inventory.unpin(checkout.reservationId).onErr { inventoryError ->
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
     * shopper could cause, and a failure is a bug. The request that paid and the capture's webhook
     * can both get here for a checkout, so each step that the other has done already is left alone.
     */
    private suspend fun finishCompletion(
        checkout: Checkout,
        products: Map<ProductId, Product>,
        captureId: String
    ): Checkout {
        // The cart and the order are aggregates of their own, so they're saved at once, and the
        // checkout last, since a checkout that's completed is one whose sale is finished
        coroutineScope {
            val cart = async { checkOutCart(checkout) }
            val order = async { placeOrderOnce(checkout, products, captureId) }
            awaitAll(cart, order)
        }
        return completeOnce(checkout)
    }

    /**
     * A completing checkout holds its cart until it checks it out, so a cart it doesn't hold has
     * been checked out already, and so has one that's gone, since only a cart nothing holds can be
     * merged away once its shopper signs in. Only the checkout can change a cart it holds, so a
     * conflict means that the other finisher checked it out first.
     */
    private suspend fun checkOutCart(checkout: Checkout) {
        val cart = cartRepository.findCart(checkout.cartId) ?: return
        val held = cart.heldBy(checkout.id) ?: return
        cartRepository.save(held.checkOut(clock())).onErr { error ->
            if (cartRepository.findCart(checkout.cartId)?.heldBy(checkout.id) != null) {
                throw IllegalStateException(
                    "Could not check out cart ${cart.id}, which only its checkout can change: $error"
                )
            }
        }
    }

    /** The order's ID is the checkout's, so one that exists already was placed by the other finisher */
    private suspend fun placeOrderOnce(
        checkout: Checkout,
        products: Map<ProductId, Product>,
        captureId: String
    ) {
        if (orderRepository.findById(OrderId(checkout.id.value)) != null) {
            return
        }
        orderRepository.save(placeOrder(checkout, products, captureId)).onErr { error ->
            if (error !is OrderAlreadyExists) {
                throw IllegalStateException(
                    "Could not place order ${checkout.id}, whose ID only this checkout uses: $error"
                )
            }
        }
    }

    /**
     * Completing publishes CheckoutPaid, and inventory sells the pinned stock when it hears of it,
     * so the stock shows as held for a moment after the sale. Only completing can change a
     * completing checkout, so a conflict means that the other finisher completed it first.
     */
    private suspend fun completeOnce(checkout: Checkout): Checkout {
        val completed = paying(checkout).complete(clock())
        return checkoutRepository.save(completed).mapBoth(
            success = { checkout.applyEvent(completed) },
            failure = { error ->
                checkoutRepository.findById(checkout.id)?.takeIf { it.status == CheckoutStatus.Completed }
                    ?: throw IllegalStateException(
                        "Could not complete checkout ${checkout.id}, which only completing can change: $error"
                    )
            }
        )
    }

    /**
     * The processor took money, as its webhook says, so the sale is finished if the request that
     * paid didn't finish it, such as when the server stopped. Every webhook names the checkout it's
     * for as its reference. A webhook that isn't a capture, or one for a reference that isn't a
     * checkout, isn't sales' to act on.
     *
     * @param event the processor's webhook
     * @return nothing if it's handled, or isn't sales', or a [CheckoutServiceError] such as
     * [CheckoutServiceError.PaidCheckoutNotCompleting] for money taken for nothing, which a person
     * has to refund
     */
    suspend fun handle(event: PaymentEvent): Result<Unit, CheckoutServiceError> =
        when (event) {
            is PaymentCaptured -> CheckoutId.of(event.reference).mapBoth(
                success = { id -> finishCaptured(id, event.captureId) },
                failure = { Ok(Unit) }
            )
            is PaymentAuthorized, is PaymentVoided, is PaymentRefunded, is PaymentFailed -> Ok(Unit)
        }.publishError()

    /**
     * Finishes a sale whose money was captured, unless it's finished already. Only a completing
     * checkout takes money, so one that's active or ended has been paid for without being bought,
     * which a person has to put right.
     */
    private suspend fun finishCaptured(id: CheckoutId, captureId: String): Result<Unit, CheckoutServiceError> {
        val checkout = checkoutRepository.findById(id) ?: return Ok(Unit)
        return when (val status = checkout.status) {
            CheckoutStatus.Completed -> Ok(Unit)
            CheckoutStatus.Completing -> {
                finishPaid(checkout, captureId, clock())
                Ok(Unit)
            }
            CheckoutStatus.Active, is CheckoutStatus.Ended -> Err(PaidCheckoutNotCompleting(id, status))
        }
    }

    /** The checkout as the request paying for it sees it, which only that request asks for */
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
                    unitPrice = line.unitPrice,
                    photo = product.photos.firstOrNull()
                )
            },
            captureId,
            placedAt = clock()
        )

    /**
     * Ends the checkout and returns its stock. Cancelling again returns its status without
     * changing it, and cancelling one that was already due to expire records that it expired.
     *
     * @param shopperId the shopper, whose cart's checkout it must be
     * @param id the checkout
     * @return the ended checkout, or a [CheckoutServiceError] saying why it can't be cancelled,
     * such as one that's being paid for
     */
    suspend fun cancel(shopperId: ShopperId, id: CheckoutId): Result<CheckoutView, CheckoutServiceError> =
        tryToCancel(shopperId, id).map { viewOf(it) }.publishError()

    /** Ends the checkout, unless it has ended already, and gives back its stock and its cart */
    private suspend fun tryToCancel(shopperId: ShopperId, id: CheckoutId): Result<Checkout, CheckoutServiceError> =
        findOwnCheckout(shopperId, id).andThen { existing ->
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
        inventory.release(checkout.reservationId, at).onErr { error ->
            throw IllegalStateException(
                "Could not release ${checkout.reservationId} for ended checkout ${checkout.id}: $error"
            )
        }
        val held = cartRepository.findCart(checkout.cartId)?.heldBy(checkout.id) ?: return
        // Only another ending can change a held cart, so a conflict means that it has already ended
        val _ = cartRepository.save(held.endCheckout(at))
    }

    /**
     * Records the checkouts that have expired, and releases expired stock. Checkouts are still
     * checked for expiry when used, so a failure is reported rather than thrown, and the next run
     * tries again. It's one run, which a periodic job repeats.
     *
     * @return what happened, which is also reported: [CheckoutsExpired] if any expired,
     * [CheckoutServiceError.CheckoutExpiryFailed] if the run failed, or nothing if none was due
     */
    suspend fun expireReservations(): List<ServiceEvent> {
        val at = clock()
        return try {
            val _ = inventory.expireReservations(at)
            val expired = expireDue(at)
            if (expired > 0) {
                val event = CheckoutsExpired(at, expired)
                serviceLog.recordEvent(event)
                listOf(event)
            }
            else {
                emptyList()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = CheckoutExpiryFailed(at, e)
            serviceLog.recordError(failed)
            listOf(failed)
        }
    }

    /**
     * How many due checkouts were recorded as expired, read a batch at a time so that a backlog
     * never has to be held at once. Each batch starts after the last checkout of the one before,
     * so one that another request changed first is passed over rather than read again.
     */
    private suspend fun expireDue(at: Instant): Int {
        var expired = 0
        var after: CheckoutCursor? = null
        do {
            val due = checkoutRepository.findDue(at, after, Page.SIZE)
            expired += due.items.count { checkout -> expire(checkout, at) }
            after = due.next
        } while (after != null)
        return expired
    }

    /**
     * Settles checkouts left completing by a request that stopped part way, such as when the server
     * stopped, which nothing else would ever finish: the checkout would hold its cart, and its
     * stock would stay pinned, for good. A checkout counts once it began paying [RECOVERY_AFTER]
     * ago, long after any request would have finished. The processor says whether its money was
     * taken: if so, the sale is finished, and if not, its stock is unpinned and it's active again,
     * to be paid for or to expire. A checkout whose money was taken is usually finished from the
     * capture's webhook long before then, so this is mostly for one that stopped before paying.
     * A failure is reported rather than thrown, so the next run tries again. It's one run, which a
     * periodic job repeats.
     *
     * @return what happened, which is also reported: [CompletionsRecovered] if any were settled,
     * [CheckoutServiceError.CompletionRecoveryFailed] if the run failed, or nothing if none was due
     */
    suspend fun recoverCompletions(): List<ServiceEvent> {
        val at = clock()
        return try {
            val recovered = checkoutRepository
                .findCompleting(since = at - RECOVERY_AFTER)
                .mapNotNull { recover(it, at) }

            if (recovered.isEmpty()) {
                emptyList()
            }
            else {
                val event = CompletionsRecovered(
                    at,
                    completed = recovered.count { it == Recovered.COMPLETED },
                    abandoned = recovered.count { it == Recovered.ABANDONED }
                )
                serviceLog.recordEvent(event)
                listOf(event)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            val failed = CompletionRecoveryFailed(at, e)
            serviceLog.recordError(failed)
            listOf(failed)
        }
    }

    /** What recovering a checkout did: finished its sale, or made it active again */
    private enum class Recovered { COMPLETED, ABANDONED }

    /**
     * How [checkout] was settled, or null if the processor can't say yet, or can't yet release a
     * hold, so the next run tries again
     */
    private suspend fun recover(checkout: Checkout, at: Instant): Recovered? =
        paymentProcessor.findCapture(checkout.id.toString()).mapBoth(
            success = { capture ->
                if (capture != null) {
                    finishPaid(checkout, capture.id, at)
                    Recovered.COMPLETED
                }
                else if (abandonUnpaid(checkout, at)) {
                    Recovered.ABANDONED
                }
                else {
                    null
                }
            },
            failure = { null }
        )

    /**
     * The money was taken, which only happens once every product's hold is pinned, so the sale is
     * finished from wherever the request stopped
     */
    private suspend fun finishPaid(checkout: Checkout, captureId: String, at: Instant) {
        inventory.finishStep(checkout.reservationId, at).onErr { error ->
            throw IllegalStateException(
                "Could not finish pinning ${checkout.reservationId} for paid checkout ${checkout.id}: $error"
            )
        }
        // Products can't be deleted, so a checkout's products are always there
        val products = findProducts(checkout.cartId, checkout.productIds).getOrThrow { error ->
            IllegalStateException("Paid checkout ${checkout.id} can't find its products: $error")
        }
        val _ = finishCompletion(checkout, products, captureId)
    }

    /**
     * No money was taken, so any hold still on the card is voided, the stock is unpinned, finishing
     * an unpin that stopped part way, and paying can begin again. False if a hold couldn't be
     * voided yet, which leaves the checkout as it was.
     */
    private suspend fun abandonUnpaid(checkout: Checkout, at: Instant): Boolean {
        if (!voidHolds(checkout)) {
            return false
        }
        val reservation = inventory.findReservation(checkout.reservationId)
        val unpinned = if (reservation?.status == ReservationStatus.Pinned) {
            inventory.unpin(checkout.reservationId)
        }
        else {
            inventory.finishStep(checkout.reservationId, at)
        }
        unpinned.onErr { error ->
            throw IllegalStateException(
                "Could not unpin ${checkout.reservationId} for unpaid checkout ${checkout.id}: $error"
            )
        }
        // A conflict means the request finished after all, which leaves the checkout as it said
        val _ = checkoutRepository.save(paying(checkout).abandon(clock()))
        return true
    }

    /**
     * Voids every authorization the processor still holds for [checkout], saying whether it could.
     * Each is voided under a key of its own, so a void that's repeated after a lost answer is safe.
     */
    private suspend fun voidHolds(checkout: Checkout): Boolean =
        paymentProcessor.findAuthorizations(checkout.id.toString())
            .mapBoth(
                success = { held ->
                    held.all { authorization ->
                        paymentProcessor.void(
                            authorizationId = authorization.id,
                            idempotencyKey = "${authorization.id}:void"
                        ).mapBoth(
                            success = { true },
                            // Captured or voided since it was found, so it holds nothing more
                            failure = { error -> error is AuthorizationClosed }
                        )
                    }
                },
                failure = { false }
            )

    /**
     * Records that a due checkout expired and returns its stock, rather than leaving both for the
     * sweep. If another request changed the checkout first, its stock is left to that request.
     */
    private suspend fun expireAndRelease(checkout: Checkout, at: Instant) {
        if (expire(checkout, at)) {
            inventory.release(checkout.reservationId, at).onErr { error ->
                throw IllegalStateException(
                    "Could not release ${checkout.reservationId} for expired checkout ${checkout.id}: $error"
                )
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

    /** The checkout with [id] */
    private suspend fun findCheckout(id: CheckoutId): Result<Checkout, CheckoutServiceError> =
        checkoutRepository.findById(id).toResultOr { CheckoutRefused(CheckoutNotFound(id)) }

    /**
     * Saves what [decide] returns, and returns the checkout as it is afterwards. If another request
     * changed the checkout first, it handles the command again on the latest and saves that, which
     * may refuse, such as once it's being paid for, or may go ahead, such as when paying began and
     * was abandoned in between. Each save checks the version, so only one request makes each change.
     * It's handled at most [attempts] times.
     */
    private suspend fun change(
        checkout: Checkout,
        attempts: Int = MAX_ATTEMPTS,
        decide: (Checkout) -> Result<CheckoutEvent, CheckoutError>
    ): Result<Checkout, CheckoutServiceError> {
        check(attempts > 0) { "Checkout ${checkout.id} kept changing while it was being changed" }
        return decide(checkout)
            .andThen { event -> checkoutRepository.save(event).map { checkout.applyEvent(event) } }
            .orElse { error ->
                if (error is CheckoutVersionConflict) {
                    val latest = checkoutRepository.findById(checkout.id)
                        ?: throw IllegalStateException("Checkout ${checkout.id} is missing after a version conflict")
                    change(latest, attempts - 1, decide)
                }
                else {
                    Err(CheckoutRefused(error))
                }
            }
    }

    /** Saves a change that only this request can make, so a refusal is a bug */
    private suspend fun save(checkout: Checkout, event: CheckoutEvent): Checkout {
        checkoutRepository.save(event).onErr { error ->
            throw IllegalStateException("Could not save ${event::class.simpleName} for checkout ${checkout.id}: $error")
        }
        return checkout.applyEvent(event)
    }

    /** The checkout with the products it's buying that still exist */
    private suspend fun viewOf(checkout: Checkout): CheckoutView =
        CheckoutView(checkout, productRepository.findByIds(checkout.productIds))

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, CheckoutServiceError>.publishError(): Result<T, CheckoutServiceError> =
        onErr { error -> serviceLog.recordError(error) }

    private companion object {
        // Far longer than any request takes to pay, so a checkout still completing after it was left
        // by a request that stopped. With a real processor, its slowest call would decide this.
        val RECOVERY_AFTER = 5.minutes

        // Far longer than any request takes to start a checkout, so a reservation without one
        // after it was left by a request that stopped
        val STRANDED_AFTER = 1.minutes

        // Far more than the few requests that can change one checkout at once would need
        const val MAX_ATTEMPTS = 10
    }
}
