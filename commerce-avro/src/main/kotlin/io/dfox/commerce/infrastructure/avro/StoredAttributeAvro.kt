package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Attribute as AvroAttribute

/** An attribute's current state */
object StoredAttributeAvro : StoredMapping<Attribute> {

    override fun toAvro(value: Attribute): SpecificRecord =
        AvroAttribute.newBuilder()
            .setAttributeId(value.id.value.toAvro())
            .setVersion(value.version)
            .setCreatedAt(value.createdAt.toAvro())
            .setNames(value.names.toAvro())
            .build()

    override fun fromAvro(record: Any): Result<Attribute, EventDecodeFailed> =
        when (record) {
            is AvroAttribute -> binding {
                Attribute.restore(
                    id = AttributeId(record.attributeId.toUuid()),
                    version = record.version,
                    createdAt = record.createdAt.toInstant(),
                    names = record.names.toAttributeNames().bind()
                )
            }
            else -> unknown(record)
        }
}
