package io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper

import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperCreated
import io.dfox.commerce.domain.sales.shopper.ShopperLeft
import io.dfox.commerce.domain.sales.shopper.ShopperEvent
import io.dfox.commerce.infrastructure.avro.ShopperAvro
import io.dfox.commerce.infrastructure.avro.StoredShopperAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys
import kotlin.time.Instant

/**
 * Shoppers as commands, with anonymous shoppers listed by when each last changed, so the sweep reads
 * only those left long enough that their cart may have gone. A shopper who leaves is removed, so the
 * copy every node keeps is the size of the shoppers in use, and their ID can't be used again.
 */
internal object ShopperSpec {
    private const val BY_LAST_CHANGE = "last-change"

    /**
     * Finds an anonymous shopper's place in the list by when they last changed.
     *
     * @param at when they last changed
     * @param id the shopper's ID
     * @return their place
     */
    fun placeOf(at: Instant, id: String): String = StateKeys.soonestFirst(BY_LAST_CHANGE, at, id)

    /** Below every shopper */
    val first = StateKeys.firstOf(BY_LAST_CHANGE)

    /** Above every shopper */
    val last = StateKeys.lastOf(BY_LAST_CHANGE)

    /** How shoppers are saved */
    val spec = AggregateSpec<ShopperEvent, Shopper>(
        name = TopicSpecs.shoppers.name,
        events = ShopperAvro,
        state = StoredShopperAvro,
        keyOf = { event -> event.id.toString() },
        sequenceNumberOf = ShopperEvent::sequenceNumber,
        creates = { event -> event is ShopperCreated },
        versionOf = Shopper::version,
        apply = { current, event ->
            when (event) {
                is ShopperCreated -> Shopper.applyCreate(event)
                is ShopperLeft -> null
                else -> checkNotNull(current) { "${event.id} was changed before it was created" }.applyEvent(event)
            }
        },
        removes = { event -> event is ShopperLeft },
        // A signed-in shopper never leaves, so only anonymous ones are listed for the sweep
        indexesOf = { shopper -> if (shopper.signedIn) emptyList() else listOf(placeOf(shopper.updatedAt, shopper.id.toString())) }
    )
}
