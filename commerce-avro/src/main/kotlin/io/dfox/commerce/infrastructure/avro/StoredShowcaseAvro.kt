package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Showcase as AvroShowcase

/** The mapping for a showcase's current state */
object StoredShowcaseAvro : StoredMapping<Showcase> {

    override fun toAvro(value: Showcase): SpecificRecord =
        AvroShowcase.newBuilder()
            .setShowcaseId(value.id.value.toAvro())
            .setVersion(value.version)
            .setCreatedAt(value.createdAt.toAvro())
            .setName(value.name.value)
            .setProducts(value.products.toAvro())
            .build()

    override fun fromAvro(record: Any): Result<Showcase, EventDecodeFailed> =
        when (record) {
            is AvroShowcase -> record.name.toShowcaseName().map { name ->
                Showcase.restore(
                    id = ShowcaseId(record.showcaseId.toUuid()),
                    version = record.version,
                    createdAt = record.createdAt.toInstant(),
                    name,
                    products = record.products.toProductIds()
                )
            }
            else -> unknown(record)
        }
}
