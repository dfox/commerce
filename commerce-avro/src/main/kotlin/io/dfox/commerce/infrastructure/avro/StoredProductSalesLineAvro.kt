package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.service.reporting.ProductSalesLine
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.stored.ProductSalesLine as AvroProductSalesLine

/** The mapping for one product's sales, which a store keeps under the product's ID */
object StoredProductSalesLineAvro : StoredMapping<ProductSalesLine> {

    override fun toAvro(value: ProductSalesLine): SpecificRecord =
        AvroProductSalesLine.newBuilder()
            .setUnitsSold(value.unitsSold)
            .setRevenue(value.revenue.toAvro())
            .build()

    override fun fromAvro(record: Any): Result<ProductSalesLine, EventDecodeFailed> =
        when (record) {
            is AvroProductSalesLine -> record.revenue.toMoney().map { revenue -> ProductSalesLine(record.unitsSold, revenue) }
            else -> unknown(record)
        }
}
