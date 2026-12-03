package io.dfox.commerce.infrastructure.messaging.kafka.sales.cart

import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartCreated
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.cart.CartExpired
import io.dfox.commerce.domain.sales.cart.CartMerged
import io.dfox.commerce.infrastructure.avro.CartAvro
import io.dfox.commerce.infrastructure.avro.StoredCartAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import kotlin.time.Instant

/**
 * Carts as commands, listed by when each last changed, so the sweep reads only those left long
 * enough to expire. An expired or merged cart is removed, with its history, so the copy every node keeps is
 * the size of the carts in use, though the carts topic keeps every cart ever made.
 */
internal object CartSpec {
    private const val BY_LAST_CHANGE = "last-change"

    /**
     * Finds a cart's place in the list by when it last changed.
     *
     * @param at when it last changed
     * @param id the cart's ID
     * @return its place
     */
    fun placeOf(at: Instant, id: String): String = StateKeys.soonestFirst(BY_LAST_CHANGE, at, id)

    /** Below every cart */
    val first = StateKeys.firstOf(BY_LAST_CHANGE)

    /** Above every cart */
    val last = StateKeys.lastOf(BY_LAST_CHANGE)

    /** How carts are saved */
    val spec = AggregateSpec<CartEvent, Cart>(
        name = TopicSpecs.carts.name,
        events = CartAvro,
        state = StoredCartAvro,
        keyOf = { event -> event.id.toString() },
        sequenceNumberOf = CartEvent::sequenceNumber,
        creates = { event -> event is CartCreated },
        versionOf = Cart::version,
        apply = { current, event ->
            when (event) {
                is CartCreated -> Cart.applyCreate(event)
                is CartExpired, is CartMerged -> null
                else -> checkNotNull(current) { "${event.id} was changed before it was created" }.applyEvent(event)
            }
        },
        removes = { event -> event is CartExpired || event is CartMerged },
        indexesOf = { cart -> listOf(placeOf(cart.updatedAt, cart.id.toString())) },
        keepsHistory = true
    )
}
