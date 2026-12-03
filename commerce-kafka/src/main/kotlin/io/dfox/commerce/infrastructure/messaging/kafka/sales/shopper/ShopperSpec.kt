package io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper

import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperCreated
import io.dfox.commerce.domain.sales.shopper.ShopperEvent
import io.dfox.commerce.infrastructure.avro.ShopperAvro
import io.dfox.commerce.infrastructure.avro.StoredShopperAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec

/** Shoppers as commands, which are only ever read one at a time, by their ID */
internal object ShopperSpec {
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
            if (event is ShopperCreated) {
                Shopper.applyCreate(event)
            }
            else {
                checkNotNull(current) { "${event.id} was changed before it was created" }.applyEvent(event)
            }
        }
    )
}
