package io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout

import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutCursor
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutStarted
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.infrastructure.avro.CheckoutAvro
import io.dfox.commerce.infrastructure.avro.StoredCheckoutAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import io.dfox.commerce.infrastructure.messaging.kafka.salesPublication

/**
 * Checkouts as commands. A checkout is listed under its cart while it's open, by when it expires
 * while it's active, so the sweep reads only those due, and among those being paid for, so a
 * stopped payment is found without reading every checkout. Its cart's open checkout is a place of
 * its own, with the checkout's ID in it, so a checkout that ends can't take a newer one's place
 * with it. Sales tells the other contexts when one is paid for, in the same transaction.
 */
internal object CheckoutSpec {
    private const val OPEN_BY_CART = "open-by-cart"
    private const val ACTIVE_BY_EXPIRY = "active-by-expiry"
    private const val COMPLETING = "completing"

    /**
     * Finds the range of a cart's open checkouts.
     *
     * @param cartId the cart
     * @return the keys below and above the places of its open checkouts
     */
    fun openOf(cartId: String): Pair<String, String> = StateKeys.indexOf("$OPEN_BY_CART/$cartId/") to StateKeys.indexOf("$OPEN_BY_CART/$cartId/\uffff")

    /**
     * Finds a checkout's place among the active checkouts, by when it expires.
     *
     * @param cursor where the checkout is in the list
     * @return its place
     */
    fun activePlaceOf(cursor: CheckoutCursor): String = StateKeys.soonestFirst(ACTIVE_BY_EXPIRY, cursor.expiresAt, cursor.checkoutId.toString())

    /** Below every active checkout */
    val firstActive = StateKeys.firstOf(ACTIVE_BY_EXPIRY)
    /** Above every active checkout */
    val lastActive = StateKeys.lastOf(ACTIVE_BY_EXPIRY)
    /** Below every checkout being paid for */
    val firstCompleting = StateKeys.firstOf(COMPLETING)
    /** Above every checkout being paid for */
    val lastCompleting = StateKeys.lastOf(COMPLETING)

    /** How checkouts are saved */
    val spec = AggregateSpec<CheckoutEvent, Checkout>(
        name = TopicSpecs.checkouts.name,
        events = CheckoutAvro,
        state = StoredCheckoutAvro,
        keyOf = { event -> event.checkoutId.toString() },
        sequenceNumberOf = CheckoutEvent::sequenceNumber,
        creates = { event -> event is CheckoutStarted },
        versionOf = Checkout::version,
        apply = { current, event ->
            if (event is CheckoutStarted) {
                Checkout.applyStarted(event)
            }
            else {
                checkNotNull(current) { "${event.checkoutId} was changed before it was started" }.applyEvent(event)
            }
        },
        indexesOf = { checkout ->
            when (checkout.status) {
                CheckoutStatus.Active -> listOf(
                    "$OPEN_BY_CART/${checkout.cartId}/${checkout.id}",
                    activePlaceOf(CheckoutCursor.of(checkout))
                )

                CheckoutStatus.Completing -> listOf(
                    "$OPEN_BY_CART/${checkout.cartId}/${checkout.id}",
                    "$COMPLETING/${checkout.id}"
                )

                CheckoutStatus.Completed, is CheckoutStatus.Ended -> emptyList()
            }
        },
        publications = listOf(salesPublication(CheckoutEvent.Companion::integrationEventFor))
    )
}
