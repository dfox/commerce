package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.Product as AvroProduct

/** The mapping for a product's current state */
object StoredProductAvro : StoredMapping<Product> {

    override fun toAvro(value: Product): SpecificRecord =
        AvroProduct.newBuilder()
            .setProductId(value.id.value.toAvro())
            .setVersion(value.version)
            .setSku(value.sku.value)
            .setTranslations(value.translations.toAvro())
            .setAttributes(value.attributes.toAvro())
            .setPrice(value.price.toAvro())
            .setPhotos(value.photos.toAvro())
            .setFamilyId(value.familyId?.value?.toAvro())
            .build()

    override fun fromAvro(record: Any): Result<Product, EventDecodeFailed> =
        when (record) {
            is AvroProduct -> binding {
                Product.restore(
                    id = ProductId(record.productId.toUuid()),
                    version = record.version,
                    sku = record.sku.toSku().bind(),
                    translations = record.translations.toTranslations().bind(),
                    attributes = record.attributes.toAttributes().bind(),
                    price = record.price.toMoney().bind(),
                    photos = record.photos.toPhotoIds(),
                    familyId = record.familyId?.let { familyId -> ProductFamilyId(familyId.toUuid()) }
                )
            }
            else -> unknown(record)
        }
}
