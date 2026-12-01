package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseCreated
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductAdded
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductRemoved
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductsReordered
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.showcases.ShowcaseCreated as AvroShowcaseCreated
import io.dfox.commerce.avro.showcases.ShowcaseProductAdded as AvroShowcaseProductAdded
import io.dfox.commerce.avro.showcases.ShowcaseProductRemoved as AvroShowcaseProductRemoved
import io.dfox.commerce.avro.showcases.ShowcaseProductsReordered as AvroShowcaseProductsReordered

/** The mapping for a showcase's events */
object ShowcaseAvro : AvroMapping<ShowcaseEvent> {

    override fun toAvro(event: ShowcaseEvent): SpecificRecord =
        when (event) {
            is ShowcaseCreated -> AvroShowcaseCreated.newBuilder()
                .setShowcaseId(event.showcaseId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setName(event.name.value)
                .setProducts(event.products.toAvro())
                .build()
            is ShowcaseProductAdded -> AvroShowcaseProductAdded.newBuilder()
                .setShowcaseId(event.showcaseId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .build()
            is ShowcaseProductRemoved -> AvroShowcaseProductRemoved.newBuilder()
                .setShowcaseId(event.showcaseId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProductId(event.productId.value.toAvro())
                .build()
            is ShowcaseProductsReordered -> AvroShowcaseProductsReordered.newBuilder()
                .setShowcaseId(event.showcaseId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setProducts(event.products.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<ShowcaseEvent, EventDecodeFailed> =
        when (record) {
            is AvroShowcaseCreated -> record.name.toShowcaseName().map { name ->
                ShowcaseCreated(
                    showcaseId = ShowcaseId(record.showcaseId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    name,
                    products = record.products.toProductIds()
                )
            }
            is AvroShowcaseProductAdded -> Ok(
                ShowcaseProductAdded(
                    showcaseId = ShowcaseId(record.showcaseId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid())
                )
            )
            is AvroShowcaseProductRemoved -> Ok(
                ShowcaseProductRemoved(
                    showcaseId = ShowcaseId(record.showcaseId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    productId = ProductId(record.productId.toUuid())
                )
            )
            is AvroShowcaseProductsReordered -> Ok(
                ShowcaseProductsReordered(
                    showcaseId = ShowcaseId(record.showcaseId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    products = record.products.toProductIds()
                )
            )
            else -> unknown(record)
        }
}

/**
 * Writes the products a showcase shows.
 *
 * @return each product's ID, in order
 */
@JvmName("productIdsToAvro")
internal fun List<ProductId>.toAvro(): List<java.util.UUID> = map { product -> product.value.toAvro() }

/**
 * Reads the products a showcase shows.
 *
 * @return each product's ID, in order
 */
internal fun List<java.util.UUID>.toProductIds(): List<ProductId> = map { product -> ProductId(product.toUuid()) }
