package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductUpdated
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.products.ProductCreated as AvroProductCreated
import io.dfox.commerce.avro.products.ProductUpdated as AvroProductUpdated

/** A product's events */
object ProductAvro : AvroMapping<ProductEvent> {

    override fun toAvro(event: ProductEvent): SpecificRecord =
        when (event) {
            is ProductCreated -> AvroProductCreated.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setSku(event.sku.value)
                .setTranslations(event.translations.toAvro())
                .setAttributes(event.attributes.toAvro())
                .setPrice(event.price.toAvro())
                .build()
            is ProductUpdated -> AvroProductUpdated.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setTranslations(event.translations.toAvro())
                .setAttributes(event.attributes.toAvro())
                .setPrice(event.price.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<ProductEvent, EventDecodeFailed> =
        when (record) {
            is AvroProductCreated -> binding {
                ProductCreated(
                    productId = ProductId(record.productId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    sku = record.sku.toSku().bind(),
                    translations = record.translations.toTranslations().bind(),
                    attributes = record.attributes.toAttributes().bind(),
                    price = record.price.toMoney().bind()
                )
            }
            is AvroProductUpdated -> binding {
                ProductUpdated(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    translations = record.translations.toTranslations().bind(),
                    attributes = record.attributes.toAttributes().bind(),
                    price = record.price.toMoney().bind()
                )
            }
            else -> unknown(record)
        }
}
