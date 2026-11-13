package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import io.dfox.commerce.domain.catalog.attribute.AttributeCreated
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeRenamed
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.attributes.AttributeCreated as AvroAttributeCreated
import io.dfox.commerce.avro.attributes.AttributeRenamed as AvroAttributeRenamed

/** An attribute's events */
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
            is AvroAttributeCreated -> binding {
                AttributeCreated(
                    attributeId = AttributeId(record.attributeId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    names = record.names.toAttributeNames().bind()
                )
            }
            is AvroAttributeRenamed -> binding {
                AttributeRenamed(
                    attributeId = AttributeId(record.attributeId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    names = record.names.toAttributeNames().bind()
                )
            }
            else -> unknown(record)
        }
}
