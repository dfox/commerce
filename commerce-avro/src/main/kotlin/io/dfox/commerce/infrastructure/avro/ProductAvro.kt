package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import com.github.michaelbull.result.zip
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductJoinedFamily
import io.dfox.commerce.domain.catalog.product.ProductPhotoAdded
import io.dfox.commerce.domain.catalog.product.ProductPhotoRemoved
import io.dfox.commerce.domain.catalog.product.ProductPhotosReordered
import io.dfox.commerce.domain.catalog.product.ProductUpdated
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.products.ProductCreated as AvroProductCreated
import io.dfox.commerce.avro.products.ProductJoinedFamily as AvroProductJoinedFamily
import io.dfox.commerce.avro.products.ProductPhotoAdded as AvroProductPhotoAdded
import io.dfox.commerce.avro.products.ProductPhotoRemoved as AvroProductPhotoRemoved
import io.dfox.commerce.avro.products.ProductPhotosReordered as AvroProductPhotosReordered
import io.dfox.commerce.avro.products.ProductUpdated as AvroProductUpdated

/** The mapping for a product's events */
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
            is ProductPhotoAdded -> AvroProductPhotoAdded.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setPhotoId(event.photoId.value.toAvro())
                .build()
            is ProductPhotoRemoved -> AvroProductPhotoRemoved.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setPhotoId(event.photoId.value.toAvro())
                .build()
            is ProductPhotosReordered -> AvroProductPhotosReordered.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setPhotos(event.photos.toAvro())
                .build()
            is ProductJoinedFamily -> AvroProductJoinedFamily.newBuilder()
                .setProductId(event.productId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setFamilyId(event.familyId.value.toAvro())
                .setAttributes(event.attributes.toAvro())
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
            is AvroProductUpdated -> zip(
                { record.translations.toTranslations() },
                { record.attributes.toAttributes() },
                { record.price.toMoney() }
            ) { translations, attributes, price ->
                ProductUpdated(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    translations,
                    attributes,
                    price
                )
            }
            is AvroProductPhotoAdded -> Ok(
                ProductPhotoAdded(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    photoId = PhotoId(record.photoId.toUuid())
                )
            )
            is AvroProductPhotoRemoved -> Ok(
                ProductPhotoRemoved(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    photoId = PhotoId(record.photoId.toUuid())
                )
            )
            is AvroProductPhotosReordered -> Ok(
                ProductPhotosReordered(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    photos = record.photos.toPhotoIds()
                )
            )
            is AvroProductJoinedFamily -> record.attributes.toAttributes().map { attributes ->
                ProductJoinedFamily(
                    productId = ProductId(record.productId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    familyId = ProductFamilyId(record.familyId.toUuid()),
                    attributes
                )
            }
            else -> unknown(record)
        }
}

/**
 * Writes a product's photos.
 *
 * @return each photo's ID, in order
 */
internal fun List<PhotoId>.toAvro(): List<java.util.UUID> = map { photo -> photo.value.toAvro() }

/**
 * Reads a product's photos.
 *
 * @return each photo's ID, in order
 */
internal fun List<java.util.UUID>.toPhotoIds(): List<PhotoId> = map { photo -> PhotoId(photo.toUuid()) }
