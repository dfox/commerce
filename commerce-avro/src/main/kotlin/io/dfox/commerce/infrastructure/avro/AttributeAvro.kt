package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeRenamed
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.attributes.AttributeCreated as AvroAttributeCreated
import io.dfox.commerce.avro.attributes.AttributeRenamed as AvroAttributeRenamed

/** The mapping for an attribute's events */
object AttributeAvro : AvroMapping<AttributeEvent> {

    override fun toAvro(event: AttributeEvent): SpecificRecord =
        when (event) {
            is AttributeCreated -> AvroAttributeCreated.newBuilder()
                .setAttributeId(event.attributeId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setNames(event.names.toAvro())
                .build()
            is AttributeRenamed -> AvroAttributeRenamed.newBuilder()
                .setAttributeId(event.attributeId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setNames(event.names.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<AttributeEvent, EventDecodeFailed> =
        when (record) {
            is AvroAttributeCreated -> record.names.toAttributeNames().map { names ->
                AttributeCreated(
                    attributeId = AttributeId(record.attributeId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    names
                )
            }
            is AvroAttributeRenamed -> record.names.toAttributeNames().map { names ->
                AttributeRenamed(
                    attributeId = AttributeId(record.attributeId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    names
                )
            }
            else -> unknown(record)
        }
}
