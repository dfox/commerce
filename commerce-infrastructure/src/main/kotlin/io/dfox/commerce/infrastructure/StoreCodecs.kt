package io.dfox.commerce.infrastructure

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.infrastructure.avro.AttributeAvro
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.CartAvro
import io.dfox.commerce.infrastructure.avro.CheckoutAvro
import io.dfox.commerce.infrastructure.avro.InventoryAvro
import io.dfox.commerce.infrastructure.avro.OrderAvro
import io.dfox.commerce.infrastructure.avro.PaymentWebhookAvro
import io.dfox.commerce.infrastructure.avro.PaymentsAvro
import io.dfox.commerce.infrastructure.avro.ProductAvro
import io.dfox.commerce.infrastructure.avro.ReservationAvro
import io.dfox.commerce.infrastructure.avro.StockAvro
import io.dfox.commerce.infrastructure.avro.StoredAttributeAvro
import io.dfox.commerce.infrastructure.avro.StoredCartAvro
import io.dfox.commerce.infrastructure.avro.StoredCheckoutAvro
import io.dfox.commerce.infrastructure.avro.StoredDeadLetterAvro
import io.dfox.commerce.infrastructure.avro.StoredInventoryItemAvro
import io.dfox.commerce.infrastructure.avro.StoredMapping
import io.dfox.commerce.infrastructure.avro.StoredMoneyAvro
import io.dfox.commerce.infrastructure.avro.StoredOrderAvro
import io.dfox.commerce.infrastructure.avro.StoredProductAvro
import io.dfox.commerce.infrastructure.avro.StoredProductSalesLineAvro
import io.dfox.commerce.infrastructure.avro.StoredReservationAvro
import io.dfox.commerce.infrastructure.catalog.attribute.EventSourcedAttributeRepository
import io.dfox.commerce.infrastructure.catalog.product.EventSourcedProductRepository
import io.dfox.commerce.infrastructure.cluster.StreamOwners
import io.dfox.commerce.infrastructure.inventory.EventSourcedInventoryRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedReservationRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedRestockRepository
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.operations.deadletter.EventSourcedDeadLetterRepository
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.payments.EventSourcedRefundRepository
import io.dfox.commerce.infrastructure.reporting.StoredProductSalesReport
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.sales.checkout.EventSourcedCheckoutRepository
import io.dfox.commerce.infrastructure.sales.order.EventSourcedOrderRepository
import io.dfox.commerce.infrastructure.store.StoreCodec
import io.dfox.commerce.infrastructure.store.ValueSpec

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
        state(EventSourcedProductRepository.PRODUCTS, StoredProductAvro),
        state(EventSourcedProductRepository.VERSIONS, StoredProductAvro),
        event(EventSourcedProductRepository.EVENTS, ProductAvro),
        state(EventSourcedAttributeRepository.ATTRIBUTES, StoredAttributeAvro),
        event(EventSourcedAttributeRepository.EVENTS, AttributeAvro),
        state(EventSourcedCartRepository.SNAPSHOTS, StoredCartAvro),
        event(EventSourcedCartRepository.EVENTS, CartAvro),
        number(EventSourcedCartRepository.VERSIONS),
        number(EventSourcedCartRepository.EXPIRED),
        state(EventSourcedCheckoutRepository.CHECKOUTS, StoredCheckoutAvro),
        event(EventSourcedCheckoutRepository.EVENTS, CheckoutAvro),
        text(EventSourcedCheckoutRepository.OPEN_BY_CART),
        state(EventSourcedOrderRepository.ORDERS, StoredOrderAvro),
        event(EventSourcedOrderRepository.EVENTS, OrderAvro),
        text(EventSourcedOrderRepository.ORDER_IDS_BY_RETURN),
        state(EventSourcedInventoryRepository.ITEMS, StoredInventoryItemAvro),
        event(EventSourcedInventoryRepository.EVENTS, StockAvro),
        event(EventSourcedInventoryRepository.RETURNS, StockAvro),
        state(EventSourcedReservationRepository.RESERVATIONS, StoredReservationAvro),
        event(EventSourcedReservationRepository.EVENTS, ReservationAvro),
        text(EventSourcedReservationRepository.LATEST_BY_HOLDER),
        event(EventSourcedRestockRepository.RESTOCKS, InventoryAvro),
        event(EventSourcedRefundRepository.OUTCOMES, PaymentsAvro),
        event(FakePaymentProcessor.ANSWERS, PaymentWebhookAvro),
        event(FakePaymentProcessor.AUTHORIZATIONS, PaymentWebhookAvro),
        event(FakePaymentProcessor.CLOSINGS, PaymentWebhookAvro),
        event(FakePaymentProcessor.CAPTURES, PaymentWebhookAvro),
        event(FakePaymentProcessor.CAPTURES_BY_REFERENCE, PaymentWebhookAvro),
        state(FakePaymentProcessor.REFUNDED, StoredMoneyAvro),
        event(FakePaymentProcessor.LATEST, PaymentWebhookAvro),
        state(StoredProductSalesReport.LINES, StoredProductSalesLineAvro),
        number(StoredProductSalesReport.ORDERS),
        state(StoredProductSalesReport.REVENUE, StoredMoneyAvro),
        text(StoredProductSalesReport.LAST_COUNTED),
        text(StoredProductSalesReport.POSITIONS),
        number(StoredProductSalesReport.GENERATIONS),
        state(EventSourcedDeadLetterRepository.DEAD_LETTERS, StoredDeadLetterAvro),
        number(EventSourcedDeadLetterRepository.WAITING_COUNTS),
        text(StreamOwners.OWNERS)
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
