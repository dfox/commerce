package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.binding
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.FamilyProduct as AvroFamilyProduct
import io.dfox.commerce.avro.stored.ProductFamily as AvroProductFamily

/** The mapping for a product family's current state */
object StoredProductFamilyAvro : StoredMapping<ProductFamily> {

    override fun toAvro(value: ProductFamily): SpecificRecord =
        AvroProductFamily.newBuilder()
            .setFamilyId(value.id.value.toAvro())
            .setVersion(value.version)
            .setCreatedAt(value.createdAt.toAvro())
            .setTranslations(value.translations.toAvro())
            .setAttributes(value.attributes.toAvro())
            .setProducts(value.products.map { product -> product.toAvro() })
            .build()

    override fun fromAvro(record: Any): Result<ProductFamily, EventDecodeFailed> =
        when (record) {
            is AvroProductFamily -> binding {
                ProductFamily.restore(
                    id = ProductFamilyId(record.familyId.toUuid()),
                    version = record.version,
                    createdAt = record.createdAt.toInstant(),
                    translations = record.translations.toTranslations().bind(),
                    attributes = record.attributes.toAttributeIds(),
                    products = record.products.map { product ->
                        FamilyProduct(ProductId(product.productId.toUuid()), product.values.toVariantValues().bind())
                    }
                )
            }
            else -> unknown(record)
        }

    private fun FamilyProduct.toAvro(): AvroFamilyProduct =
        AvroFamilyProduct.newBuilder()
            .setProductId(productId.value.toAvro())
            .setValues(values.toAvro())
            .build()
}
