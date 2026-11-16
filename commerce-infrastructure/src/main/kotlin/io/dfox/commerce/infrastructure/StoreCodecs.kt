package io.dfox.commerce.infrastructure

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.infrastructure.avro.StoredMapping
import io.dfox.commerce.infrastructure.avro.StoredMoneyAvro
import io.dfox.commerce.infrastructure.avro.StoredProductSalesLineAvro
import io.dfox.commerce.infrastructure.cluster.StreamOwners
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.reporting.StoredProductSalesReport
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * How every kind of value kept in the store is written, in a store that keeps bytes, such as
 * Redis: the sales report's and the stream owners'. State is written as its record in stored.avdl,
 * so it's read back as the domain checks it. Lookups and counts are plain text.
 *
 * The application wrote every value, so one that can't be read means the store is corrupt.
 */
object StoreCodecs {

    val all: List<StoreCodec<*>> = listOf(
        state(StoredProductSalesReport.LINES, StoredProductSalesLineAvro),
        number(StoredProductSalesReport.ORDERS),
        state(StoredProductSalesReport.REVENUE, StoredMoneyAvro),
        text(StoredProductSalesReport.LAST_COUNTED),
        text(StoredProductSalesReport.POSITIONS),
        number(StoredProductSalesReport.GENERATIONS),
        text(StreamOwners.OWNERS)
    )

    private fun <V : Any> state(spec: ValueSpec<V>, mapping: StoredMapping<V>) =
        StoreCodec(spec, encode = mapping::encode) { bytes -> read(spec, mapping.decode(bytes)) }

    private fun number(spec: ValueSpec<Int>) = StoreCodec(spec, encode = { it.toString().toByteArray() }) { String(it).toInt() }

    private fun text(spec: ValueSpec<String>) = StoreCodec(spec, encode = String::toByteArray) { String(it) }

    private fun <V : Any> read(spec: ValueSpec<*>, value: Result<V, EventDecodeFailed>): V =
        value.getOrElse { error -> throw IllegalStateException("A value in ${spec.name} can't be read: ${error.reason}") }
}
