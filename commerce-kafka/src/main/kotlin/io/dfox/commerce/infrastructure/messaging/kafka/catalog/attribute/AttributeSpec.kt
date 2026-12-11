package io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute

import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.infrastructure.avro.AttributeAvro
import io.dfox.commerce.infrastructure.avro.StoredAttributeAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregateSpec
import io.dfox.commerce.infrastructure.messaging.kafka.StateKeys

/** Attributes as commands, kept in a list oldest first, for the admin's page of them */
internal object AttributeSpec {
    /** The list of attributes, oldest first */
    const val OLDEST_FIRST = "oldest-first"

    /** How attributes are saved */
    val spec = AggregateSpec<AttributeEvent, Attribute>(
        name = TopicSpecs.attributes.name,
        events = AttributeAvro,
        state = StoredAttributeAvro,
        keyOf = { event -> event.attributeId.toString() },
        sequenceNumberOf = AttributeEvent::sequenceNumber,
        creates = { event -> event is AttributeCreated },
        versionOf = Attribute::version,
        apply = { current, event ->
            if (event is AttributeCreated) {
                Attribute.Companion.applyCreate(event)
            }
            else {
                checkNotNull(current) { "${event.attributeId} was changed before it was created" }.applyEvent(event)
            }
        },
        indexesOf = { attribute ->
            listOf(
                StateKeys.soonestFirst(
                    OLDEST_FIRST,
                    attribute.createdAt,
                    attribute.id.toString()
                )
            )
        }
    )
}