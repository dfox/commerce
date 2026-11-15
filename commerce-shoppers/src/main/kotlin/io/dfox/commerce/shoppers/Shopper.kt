package io.dfox.commerce.shoppers

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.api.Cart
import io.dfox.commerce.api.Checkout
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

/**
 * How a visit ended, with the [paid] total if it was paid for, and the [failure] if it failed. A
 * visit can have both, when a request after the payment failed, and the payment still counts.
 */
data class Visit(val outcome: Outcome, val paid: BigDecimal? = null, val failure: Refusal? = null)

/**
 * One person visiting the shop through [shop], doing what their [plan] says, which was drawn
 * before the run. Their requests don't change with the shop's answers, except where a page would
 * show them something new, such as a product the admin edited, or a payment that's still going
 * through. They read each page for about its time scaled by [pause], drawn from [random], so a
 * seeded run reads for the same times too. A refusal a page would show them, such as a product
 * that sold out, doesn't change the plan, and anything a page would never show, such as a 500,
 * ends the visit as failed.
 */
class Shopper(private val shop: Shop, private val plan: Plan, private val random: Random, private val pause: Double) {

    suspend fun visit(): Visit {
        browse()?.let { return failed(it) }
        if (plan.items.isEmpty()) {
            return Visit(Outcome.FOUND_NOTHING)
        }
        val cart = fill().getOrElse { return it }
        if (cart.items.isEmpty()) {
            return Visit(Outcome.FOUND_NOTHING)
        }
        if (plan.leaveCart) {
            return Visit(Outcome.LEFT_CART)
        }
        read(CHECKOUT_READ)
        val checkout = shop.startCheckout(cart.id).getOrElse { refusal ->
            return if (refusal.status == CONFLICT) Visit(Outcome.CHECKOUT_REFUSED) else failed(refusal)
        }
        return when (val ending = plan.ending) {
            Plan.Ending.Cancel -> shop.cancel(checkout.id).getError()?.let(::failed) ?: Visit(Outcome.CANCELLED)
            Plan.Ending.LeaveCheckout -> Visit(Outcome.LEFT_AT_CHECKOUT)
            is Plan.Ending.Pay -> pay(checkout, ending)
        }
    }

    /**
     * Reads the first page of products, and then searches or narrows the list as the plan says,
     * and perhaps reads the page after. Returns what the shop refused, or null.
     */
    private suspend fun browse(): Refusal? {
        var page = shop.findProducts().getOrElse { return it }
        read(PAGE_READ)
        when (val browse = plan.browse) {
            Plan.Browse.FirstPage -> Unit
            is Plan.Browse.Search -> {
                page = shop.findProducts(query = browse.word).getOrElse { return it }
                read(PAGE_READ)
            }
            is Plan.Browse.Narrow -> {
                val _ = shop.findFacets().getOrElse { return it }
                page = shop.findProducts(attributes = listOf(browse.attribute)).getOrElse { return it }
                read(PAGE_READ)
            }
        }
        val next = page.next
        if (next != null && plan.nextPage) {
            val _ = shop.findProducts(after = next).getOrElse { return it }
            read(PAGE_READ)
        }
        return null
    }

    /**
     * A new cart with each of the plan's items, read again after each change as the shop's page
     * does, then the change of quantity and the removal the plan has, if any. A product that
     * changed since it was added is acknowledged, as a shopper reading the notice would. What it
     * returns as an error is how the visit ended.
     */
    private suspend fun fill(): Result<Cart, Visit> {
        var cart = shop.createCart().getOrElse { return Err(failed(it)) }
        for (item in plan.items) {
            // Refused only if stocking up fell short, which the report shows as a 409
            cart = shop.addItem(cart.id, item.productId, item.quantity).getOrElse { refusal ->
                if (refusal.status != CONFLICT) return Err(failed(refusal))
                cart
            }
            cart = shop.findCart(cart.id).getOrElse { return Err(failed(it)) }
            read(ITEM_READ)
        }
        plan.changeQuantity?.let { index -> cart.items.firstOrNull { it.productId == plan.items[index].productId } }?.let { item ->
            cart = shop.changeQuantity(cart.id, item.productId, item.quantity + 1).getOrElse { refusal ->
                if (refusal.status != CONFLICT) return Err(failed(refusal))
                cart
            }
            read(ITEM_READ)
        }
        plan.remove?.let { index -> cart.items.firstOrNull { it.productId == plan.items[index].productId } }?.let { item ->
            cart = shop.removeItem(cart.id, item.productId).getOrElse { return Err(failed(it)) }
            read(ITEM_READ)
        }
        cart.items.filter { it.changes.isNotEmpty() }.forEach { item ->
            cart = shop.acknowledgeChanges(cart.id, item.productId, item.productVersion).getOrElse { return Err(failed(it)) }
        }
        return Ok(cart)
    }

    /**
     * Pays for [checkout] with each card [pay] has in turn, until one goes through, or gives up.
     * Some click "Pay" twice at once, and some send it again as if the first answer was lost,
     * both of which the shop promises to treat as one payment.
     */
    private suspend fun pay(checkout: Checkout, pay: Plan.Ending.Pay): Visit {
        pay.payments.forEachIndexed { attempt, payment ->
            read(PAY_READ)
            val paid = if (payment.doubleClick) payTwiceAtOnce(checkout, payment.card) else completing(checkout, payment.card)
            val completed = paid.getOrElse { refusal ->
                if (refusal.status != PAYMENT_REQUIRED && refusal.status != BAD_REQUEST) {
                    return failed(refusal)
                }
                return@forEachIndexed
            }
            if (pay.resend) {
                // The checkout is paid for already, so sending it again changes nothing
                val total = completed.total.amount.toBigDecimal()
                val again = completing(checkout, payment.card).getOrElse { return failed(it, paid = total) }
                if (again.status != COMMITTED) {
                    return failed(Refusal(status = OK, code = again.status), paid = total)
                }
            }
            return Visit(if (attempt > 0) Outcome.PAID_AFTER_DECLINE else Outcome.PAID, completed.total.amount.toBigDecimal())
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

    private fun failed(refusal: Refusal, paid: BigDecimal? = null): Visit = Visit(Outcome.FAILED, paid, refusal)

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
