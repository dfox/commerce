package io.dfox.commerce.infrastructure.messaging.kafka.catalog.family

import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.infrastructure.avro.ProductFamilyAvro
import io.dfox.commerce.infrastructure.avro.StoredProductFamilyAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec

/** Product families as commands. A family lists its own products, so it needs no check across aggregates. */
internal object ProductFamilySpec {
    /** How product families are saved */
    val spec = AggregateSpec<ProductFamilyEvent, ProductFamily>(
        name = TopicSpecs.productFamilies.name,
        events = ProductFamilyAvro,
        state = StoredProductFamilyAvro,
        keyOf = { event -> event.familyId.toString() },
        sequenceNumberOf = ProductFamilyEvent::sequenceNumber,
        creates = { event -> event is ProductFamilyCreated },
        versionOf = ProductFamily::version,
        apply = { current, event ->
            if (event is ProductFamilyCreated) {
                ProductFamily.applyCreate(event)
            }
            else {
                checkNotNull(current) { "${event.familyId} was changed before it was created" }.applyEvent(event)
            }
        }
    )
}
