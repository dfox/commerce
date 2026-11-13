package io.dfox.commerce.shoppers

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.api.Cart
import io.dfox.commerce.api.Checkout
import io.dfox.commerce.api.Product
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import java.math.BigDecimal
import kotlin.random.Random
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.seconds
import kotlin.time.TimeSource

/** How a shopper's visit ended */
enum class Outcome {
    /** Nothing they looked at could be bought */
    FOUND_NOTHING,

    /** Left with things in their cart, which expires later */
    LEFT_CART,

    /** The checkout was refused, such as when stock ran out since the cart was filled */
    CHECKOUT_REFUSED,

    CANCELLED,

    /** Left with the checkout open, which expires with its stock after 10 minutes */
    LEFT_AT_CHECKOUT,

    /** Every card they tried was declined, and they gave up */
    GAVE_UP,

    PAID,

    /** Paid with another card after one was declined */
    PAID_AFTER_DECLINE,

    /** The shop answered with something no shopper should see, such as a 500, or didn't answer */
    FAILED,

    /** Still shopping when the run ended */
    CUT_OFF
}

/** How a visit ended, with the [paid] total if it was paid for, or the [failure] if it failed */
data class Visit(val outcome: Outcome, val paid: BigDecimal? = null, val failure: Refusal? = null)

/**
 * One person visiting the shop through [shop]. Every choice they make comes from [random], and
 * they read each page for about its time scaled by [pause], so a seeded run makes the same choices.
 * They do what the shop's own pages let a person do, and treat what a page would show them, such
 * as a declined card or a product that's sold out, as a reason to choose again or to leave.
 */
class Shopper(private val shop: Shop, private val random: Random, private val pause: Double) {

    suspend fun visit(): Visit {
        val products = browse().getOrElse { return failed(it) }
        val chosen = products.filter { it.available > 0 }.shuffled(random).take(random.nextInt(1, 4))
        if (chosen.isEmpty()) {
            return Visit(Outcome.FOUND_NOTHING)
        }
        val cart = fill(chosen).getOrElse { return it }
        if (cart.items.isEmpty()) {
            return Visit(Outcome.FOUND_NOTHING)
        }
        if (random.chance(LEAVE_CART)) {
            return Visit(Outcome.LEFT_CART)
        }
        read(CHECKOUT_READ)
        val checkout = shop.startCheckout(cart.id).getOrElse { refusal ->
            return if (refusal.status == CONFLICT) Visit(Outcome.CHECKOUT_REFUSED) else failed(refusal)
        }
        return when {
            random.chance(CANCEL) -> shop.cancel(checkout.id).getError()?.let(::failed) ?: Visit(Outcome.CANCELLED)
            random.chance(LEAVE_CHECKOUT) -> Visit(Outcome.LEFT_AT_CHECKOUT)
            else -> pay(checkout)
        }
    }

    /**
     * The products they look through before choosing: the first page, perhaps searched for by a
     * word from one of its names, or narrowed to a value of one of its attributes, and perhaps
     * the page after
     */
    private suspend fun browse(): Result<List<Product>, Refusal> {
        var page = shop.findProducts().getOrElse { return Err(it) }
        read(PAGE_READ)
        if (random.chance(SEARCH)) {
            page.items.randomOrNull(random)?.name?.split(" ")?.firstOrNull()?.let { word ->
                page = shop.findProducts(query = word).getOrElse { return Err(it) }
                read(PAGE_READ)
            }
        }
        else if (random.chance(NARROW)) {
            val facets = shop.findFacets().getOrElse { return Err(it) }
            facets.randomOrNull(random)?.let { facet ->
                facet.values.randomOrNull(random)?.let { value ->
                    page = shop.findProducts(attributes = listOf("${facet.attributeId}:${value.value}")).getOrElse { return Err(it) }
                    read(PAGE_READ)
                }
            }
        }
        val next = page.next
        if (next != null && random.chance(NEXT_PAGE)) {
            val more = shop.findProducts(after = next).getOrElse { return Err(it) }
            read(PAGE_READ)
            return Ok(page.items + more.items)
        }
        return Ok(page.items)
    }

    /**
     * A new cart with each of [chosen] in it, if it can still be had, read again after each change
     * as the shop's page does. Some shoppers change a quantity or take something out again, and
     * a product that changed since it was added is acknowledged, as a shopper reading the notice
     * would. What it returns as an error is how the visit ended.
     */
    private suspend fun fill(chosen: List<Product>): Result<Cart, Visit> {
        var cart = shop.createCart().getOrElse { return Err(failed(it)) }
        for (product in chosen) {
            val quantity = random.nextInt(1, 3).coerceAtMost(product.available)
            // Someone else may have bought the last of it since the page was read
            cart = shop.addItem(cart.id, product.id, quantity).getOrElse { refusal ->
                if (refusal.status != CONFLICT) return Err(failed(refusal))
                cart
            }
            cart = shop.findCart(cart.id).getOrElse { return Err(failed(it)) }
            read(ITEM_READ)
        }
        cart.items.randomOrNull(random)?.takeIf { random.chance(CHANGE_QUANTITY) }?.let { item ->
            cart = shop.changeQuantity(cart.id, item.productId, item.quantity + 1).getOrElse { refusal ->
                if (refusal.status != CONFLICT) return Err(failed(refusal))
                cart
            }
            read(ITEM_READ)
        }
        if (cart.items.size > 1 && random.chance(REMOVE)) {
            cart = shop.removeItem(cart.id, cart.items.random(random).productId).getOrElse { return Err(failed(it)) }
            read(ITEM_READ)
        }
        cart.items.filter { it.changes.isNotEmpty() }.forEach { item ->
            cart = shop.acknowledgeChanges(cart.id, item.productId, item.productVersion).getOrElse { return Err(failed(it)) }
        }
        return Ok(cart)
    }

    /**
     * Pays for [checkout] with a card picked at random, and tries another after a decline, or
     * gives up. Some click "Pay" twice at once, and some send it again as if the first answer was
     * lost, both of which the shop promises to treat as one payment.
     */
    private suspend fun pay(checkout: Checkout): Visit {
        var declined = false
        for (attempt in 1..MAX_CARDS) {
            read(PAY_READ)
            val card = if (declined || random.chance(GOOD_CARD)) GOOD else FAILING.random(random)
            val paid = if (random.chance(DOUBLE_CLICK)) payTwiceAtOnce(checkout, card) else completing(checkout, card)
            val completed = paid.getOrElse { refusal ->
                if (refusal.status != PAYMENT_REQUIRED && refusal.status != BAD_REQUEST) {
                    return failed(refusal)
                }
                declined = true
                if (!random.chance(TRY_AGAIN)) {
                    return Visit(Outcome.GAVE_UP)
                }
                continue
            }
            if (random.chance(RESEND)) {
                // The checkout is paid for already, so sending it again changes nothing
                val again = completing(checkout, card).getOrElse { return failed(it) }
                if (again.status != COMMITTED) {
                    return failed(Refusal(status = OK, code = again.status))
                }
            }
            return Visit(if (declined) Outcome.PAID_AFTER_DECLINE else Outcome.PAID, completed.total.amount.toBigDecimal())
        }
        return Visit(Outcome.GAVE_UP)
    }

    /** Both clicks of a double click, which should end in one payment, whichever answers first */
    private suspend fun payTwiceAtOnce(checkout: Checkout, card: String): Result<Checkout, Refusal> =
        coroutineScope {
            val answers = List(2) { async { completing(checkout, card) } }.awaitAll()
            answers.firstOrNull { it.isOk } ?: answers.first()
        }

    /**
     * Completes [checkout] with [card]. While another request for it is paying, the shop says
     * the checkout is in progress, so it asks again a little later each time, as it promises is
     * safe, for as long as a payment could take under load.
     */
    private suspend fun completing(checkout: Checkout, card: String): Result<Checkout, Refusal> {
        val started = TimeSource.Monotonic.markNow()
        var wait = FIRST_RETRY
        var answer = shop.complete(checkout.id, card)
        while (answer.getError()?.code == IN_PROGRESS && started.elapsedNow() < PAYING_WAIT) {
            delay(wait)
            wait = (wait * 2).coerceAtMost(MAX_RETRY)
            answer = shop.complete(checkout.id, card)
        }
        return answer
    }

    /** Reads a page for about [time], scaled by [pause], and never the same time twice */
    private suspend fun read(time: Duration) {
        if (pause > 0) {
            delay(time * pause * random.nextDouble(0.5, 1.5))
        }
    }

    private fun failed(refusal: Refusal): Visit = Visit(Outcome.FAILED, failure = refusal)

    private fun Random.chance(probability: Double): Boolean = nextDouble() < probability

    companion object {
        const val GOOD = "pm_card_visa"

        /** Every card that's declined, and one the processor doesn't know */
        val FAILING = listOf(
            "pm_card_chargeDeclined",
            "pm_card_chargeDeclinedInsufficientFunds",
            "pm_card_chargeDeclinedExpiredCard",
            "pm_card_chargeDeclinedProcessingError",
            "pm_card_unknown"
        )

        // How likely each choice is. A quarter leave a full cart, much as real shops find.
        private const val SEARCH = 0.3
        private const val NARROW = 0.2
        private const val NEXT_PAGE = 0.2
        private const val CHANGE_QUANTITY = 0.1
        private const val REMOVE = 0.1
        private const val LEAVE_CART = 0.25
        private const val CANCEL = 0.05
        private const val LEAVE_CHECKOUT = 0.03
        private const val GOOD_CARD = 0.75
        private const val TRY_AGAIN = 0.7
        private const val DOUBLE_CLICK = 0.05
        private const val RESEND = 0.05

        private const val MAX_CARDS = 3
        private val FIRST_RETRY = 100.milliseconds
        private val MAX_RETRY = 2.seconds
        private val PAYING_WAIT = 30.seconds

        // About how long a person spends on each page
        private val PAGE_READ = 4.seconds
        private val ITEM_READ = 2.seconds
        private val CHECKOUT_READ = 3.seconds
        private val PAY_READ = 5.seconds

        private const val OK = 200
        private const val BAD_REQUEST = 400
        private const val PAYMENT_REQUIRED = 402
        private const val CONFLICT = 409
        private const val IN_PROGRESS = "CHECKOUT_IN_PROGRESS"
        private const val COMMITTED = "COMMITTED"
    }
}
