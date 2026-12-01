package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.ProductFamilyAttributesChanged
import io.dfox.commerce.domain.catalog.family.ProductFamilyCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductAdded
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductRemoved
import io.dfox.commerce.domain.catalog.family.ProductFamilyTextUpdated
import io.dfox.commerce.domain.catalog.family.ProductFamilyValuesChanged
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.productfamilies.FamilyProduct as AvroFamilyProduct
import io.dfox.commerce.avro.productfamilies.ProductFamilyAttributesChanged as AvroProductFamilyAttributesChanged
import io.dfox.commerce.avro.productfamilies.ProductFamilyValuesChanged as AvroProductFamilyValuesChanged
import io.dfox.commerce.avro.productfamilies.ProductFamilyCreated as AvroProductFamilyCreated
import io.dfox.commerce.avro.productfamilies.ProductFamilyProductAdded as AvroProductFamilyProductAdded
import io.dfox.commerce.avro.productfamilies.ProductFamilyProductRemoved as AvroProductFamilyProductRemoved
import io.dfox.commerce.avro.productfamilies.ProductFamilyTextUpdated as AvroProductFamilyTextUpdated

/** The mapping for a product family's events */
object ProductFamilyAvro : AvroMapping<ProductFamilyEvent> {

    override fun toAvro(event: ProductFamilyEvent): SpecificRecord =
        when (event) {
            is ProductFamilyCreated -> AvroProductFamilyCreated.newBuilder()
                .setFamilyId(event.familyId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setTranslations(event.translations.toAvro())
                .setAttributes(event.attributes.toAvro())
                .build()
            is ProductFamilyTextUpdated -> AvroProductFamilyTextUpdated.newBuilder()
                .setFamilyId(event.familyId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setTranslations(event.translations.toAvro())
                .build()
            is ProductFamilyProductAdded -> AvroProductFamilyProductAdded.newBuilder()
                .setFamilyId(event.familyId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .setValues(event.values.toAvro())
                .build()
            is ProductFamilyProductRemoved -> AvroProductFamilyProductRemoved.newBuilder()
                .setFamilyId(event.familyId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .build()
            is ProductFamilyValuesChanged -> AvroProductFamilyValuesChanged.newBuilder()
                .setFamilyId(event.familyId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .setValues(event.values.toAvro())
                .build()
            is ProductFamilyAttributesChanged -> AvroProductFamilyAttributesChanged.newBuilder()
                .setFamilyId(event.familyId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setAttributes(event.attributes.toAvro())
                .setProducts(
                    event.products.map { product ->
                        AvroFamilyProduct.newBuilder()
                            .setProductId(product.productId.value.toAvro())
                            .setValues(product.values.toAvro())
                            .build()
                    }
                )
                .build()
        }

    override fun fromAvro(record: Any): Result<ProductFamilyEvent, EventDecodeFailed> =
        when (record) {
            is AvroProductFamilyCreated -> record.translations.toTranslations().map { translations ->
                ProductFamilyCreated(
                    familyId = ProductFamilyId(record.familyId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    translations,
                    attributes = record.attributes.toAttributeIds()
                )
            }
            is AvroProductFamilyTextUpdated -> record.translations.toTranslations().map { translations ->
                ProductFamilyTextUpdated(
                    familyId = ProductFamilyId(record.familyId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    translations
                )
            }
            is AvroProductFamilyProductAdded -> record.values.toVariantValues().map { values ->
                ProductFamilyProductAdded(
                    familyId = ProductFamilyId(record.familyId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid()),
                    values
                )
            }
            is AvroProductFamilyProductRemoved -> Ok(
                ProductFamilyProductRemoved(
                    familyId = ProductFamilyId(record.familyId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid())
                )
            )
            is AvroProductFamilyValuesChanged -> record.values.toVariantValues().map { values ->
                ProductFamilyValuesChanged(
                    familyId = ProductFamilyId(record.familyId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid()),
                    values
                )
            }
            is AvroProductFamilyAttributesChanged -> binding {
                ProductFamilyAttributesChanged(
                    familyId = ProductFamilyId(record.familyId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    attributes = record.attributes.toAttributeIds(),
                    products = record.products.map { product ->
                        FamilyProduct(ProductId(product.productId.toUuid()), product.values.toVariantValues().bind())
                    }
                )
            }
            else -> unknown(record)
        }
}

/**
 * Writes the attributes a family's variants differ by.
 *
 * @return each attribute's ID, in order
 */
@JvmName("attributeIdsToAvro")
internal fun List<AttributeId>.toAvro(): List<java.util.UUID> = map { attribute -> attribute.value.toAvro() }

/**
 * Reads the attributes a family's variants differ by.
 *
 * @return each attribute's ID, in order
 */
internal fun List<java.util.UUID>.toAttributeIds(): List<AttributeId> = map { attribute -> AttributeId(attribute.toUuid()) }
