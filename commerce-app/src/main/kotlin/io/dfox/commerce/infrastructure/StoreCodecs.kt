package io.dfox.commerce.infrastructure

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.CartAvro
import io.dfox.commerce.infrastructure.avro.InventoryAvro
import io.dfox.commerce.infrastructure.avro.PaymentWebhookAvro
import io.dfox.commerce.infrastructure.avro.PaymentsAvro
import io.dfox.commerce.infrastructure.avro.ProductAvro
import io.dfox.commerce.infrastructure.avro.StockAvro
import io.dfox.commerce.infrastructure.avro.StoredCartAvro
import io.dfox.commerce.infrastructure.avro.StoredCheckoutAvro
import io.dfox.commerce.infrastructure.avro.StoredInventoryItemAvro
import io.dfox.commerce.infrastructure.avro.StoredMapping
import io.dfox.commerce.infrastructure.avro.StoredMoneyAvro
import io.dfox.commerce.infrastructure.avro.StoredOrderAvro
import io.dfox.commerce.infrastructure.avro.StoredProductAvro
import io.dfox.commerce.infrastructure.avro.StoredProductSalesLineAvro
import io.dfox.commerce.infrastructure.avro.StoredReservationAvro
import io.dfox.commerce.infrastructure.catalog.product.TopicProductRepository
import io.dfox.commerce.infrastructure.inventory.TopicInventoryRepository
import io.dfox.commerce.infrastructure.inventory.TopicReservationRepository
import io.dfox.commerce.infrastructure.inventory.TopicRestockRepository
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.payments.TopicRefundRepository
import io.dfox.commerce.infrastructure.reporting.StoredProductSalesReport
import io.dfox.commerce.infrastructure.sales.cart.TopicCartRepository
import io.dfox.commerce.infrastructure.sales.checkout.TopicCheckoutRepository
import io.dfox.commerce.infrastructure.sales.order.TopicOrderRepository
import io.dfox.commerce.infrastructure.store.ValueSpec
import io.dfox.commerce.infrastructure.store.redis.StoreCodec

/**
 * How every kind of value the repositories keep is written in a store that keeps bytes, such as
 * Redis. State is written as its record in stored.avdl, and a value that is an event, such as a
 * cart's, as the event's own record, so each is read back as the domain checks it. Lookups and
 * counts are plain text.
 *
 * The application wrote every value, so one that can't be read means the store is corrupt.
 */
object StoreCodecs {

    val all: List<StoreCodec<*>> = listOf(
        state(TopicProductRepository.PRODUCTS, StoredProductAvro),
        event(TopicProductRepository.EVENTS, ProductAvro),
        state(TopicCartRepository.SNAPSHOTS, StoredCartAvro),
        event(TopicCartRepository.EVENTS, CartAvro),
        number(TopicCartRepository.VERSIONS),
        state(TopicCheckoutRepository.CHECKOUTS, StoredCheckoutAvro),
        text(TopicCheckoutRepository.OPEN_BY_CART),
        state(TopicOrderRepository.ORDERS, StoredOrderAvro),
        text(TopicOrderRepository.ORDER_IDS_BY_RETURN),
        state(TopicInventoryRepository.ITEMS, StoredInventoryItemAvro),
        event(TopicInventoryRepository.EVENTS, StockAvro),
        event(TopicInventoryRepository.RETURNS, StockAvro),
        state(TopicReservationRepository.RESERVATIONS, StoredReservationAvro),
        text(TopicReservationRepository.LATEST_BY_HOLDER),
        event(TopicRestockRepository.RESTOCKS, InventoryAvro),
        event(TopicRefundRepository.OUTCOMES, PaymentsAvro),
        event(FakePaymentProcessor.ANSWERS, PaymentWebhookAvro),
        event(FakePaymentProcessor.AUTHORIZATIONS, PaymentWebhookAvro),
        event(FakePaymentProcessor.CLOSINGS, PaymentWebhookAvro),
        event(FakePaymentProcessor.CAPTURES, PaymentWebhookAvro),
        event(FakePaymentProcessor.CAPTURES_BY_REFERENCE, PaymentWebhookAvro),
        state(FakePaymentProcessor.REFUNDED, StoredMoneyAvro),
        event(FakePaymentProcessor.LATEST, PaymentWebhookAvro),
        state(StoredProductSalesReport.LINES, StoredProductSalesLineAvro),
        number(StoredProductSalesReport.ORDERS)
    )

    private fun <V : Any> state(spec: ValueSpec<V>, mapping: StoredMapping<V>) =
        StoreCodec(spec, encode = mapping::encode) { bytes -> read(spec, mapping.decode(bytes)) }

    /** A value that's one event of [mapping]'s family, such as one kind of payment webhook */
    private inline fun <reified V : E, E : Any> event(spec: ValueSpec<V>, mapping: AvroMapping<E>) =
        StoreCodec(spec, encode = { value -> AvroCodec.encodeValue(mapping.toAvro(value)) }) { bytes ->
            val event = read(spec, AvroCodec.decodeValue(bytes).andThen(mapping::fromAvro))
            event as? V ?: throw IllegalStateException("${spec.name} holds a ${event::class.simpleName}")
        }

    private fun number(spec: ValueSpec<Int>) = StoreCodec(spec, encode = { it.toString().toByteArray() }) { String(it).toInt() }

    private fun text(spec: ValueSpec<String>) = StoreCodec(spec, encode = String::toByteArray) { String(it) }

    private fun <V : Any> read(spec: ValueSpec<*>, value: Result<V, EventDecodeFailed>): V =
        value.getOrElse { error -> throw IllegalStateException("A value in ${spec.name} can't be read: ${error.reason}") }
}
