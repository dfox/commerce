package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.combine
import com.github.michaelbull.result.map
import com.github.michaelbull.result.zip
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.order.OrderLine
import io.dfox.commerce.domain.sales.order.OrderPlaced
import io.dfox.commerce.domain.sales.order.ReturnLine
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.order.ReturnRefunded
import io.dfox.commerce.domain.sales.order.ReturnRestocked
import io.dfox.commerce.domain.sales.order.ReturnStarted
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.orders.OrderLine as AvroOrderLine
import io.dfox.commerce.avro.orders.OrderPlaced as AvroOrderPlaced
import io.dfox.commerce.avro.orders.ReturnLine as AvroReturnLine
import io.dfox.commerce.avro.orders.ReturnRefundFailed as AvroReturnRefundFailed
import io.dfox.commerce.avro.orders.ReturnRefunded as AvroReturnRefunded
import io.dfox.commerce.avro.orders.ReturnRestocked as AvroReturnRestocked
import io.dfox.commerce.avro.orders.ReturnStarted as AvroReturnStarted

/** The mapping for an order's events */
object OrderAvro : AvroMapping<OrderEvent> {

    override fun toAvro(event: OrderEvent): SpecificRecord =
        when (event) {
            is OrderPlaced -> AvroOrderPlaced.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setCreatedAt(event.createdAt.toAvro())
                .setCartId(event.cartId.value.toAvro())
                .setLines(event.lines.map { it.toAvro() })
                .setCaptureId(event.captureId)
                .build()
            is ReturnStarted -> AvroReturnStarted.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReturnId(event.returnId.value.toAvro())
                .setLines(event.lines.map { it.toAvro() })
                .build()
            is ReturnRestocked -> AvroReturnRestocked.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReturnId(event.returnId.value.toAvro())
                .setCaptureId(event.captureId)
                .setAmount(event.amount.toAvro())
                .build()
            is ReturnRefunded -> AvroReturnRefunded.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReturnId(event.returnId.value.toAvro())
                .setRefundId(event.refundId)
                .setLines(event.lines.map { it.toAvro() })
                .build()
            is ReturnRefundFailed -> AvroReturnRefundFailed.newBuilder()
                .setOrderId(event.orderId.value.toAvro())
                .setSequenceNumber(event.sequenceNumber)
                .setCreatedAt(event.createdAt.toAvro())
                .setReturnId(event.returnId.value.toAvro())
                .build()
        }

    override fun fromAvro(record: Any): Result<OrderEvent, EventDecodeFailed> =
        when (record) {
            is AvroOrderPlaced -> record.lines.map { it.toOrderLine() }.combine().map { lines ->
                OrderPlaced(
                    orderId = OrderId(record.orderId.toUuid()),
                    createdAt = record.createdAt.toInstant(),
                    cartId = CartId(record.cartId.toUuid()),
                    lines,
                    captureId = record.captureId
                )
            }
            is AvroReturnStarted -> record.lines.map { it.toReturnLine() }.combine().map { lines ->
                ReturnStarted(
                    orderId = OrderId(record.orderId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    returnId = ReturnId(record.returnId.toUuid()),
                    lines
                )
            }
            is AvroReturnRestocked -> record.amount.toMoney().map { amount ->
                ReturnRestocked(
                    orderId = OrderId(record.orderId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    returnId = ReturnId(record.returnId.toUuid()),
                    captureId = record.captureId,
                    amount
                )
            }
            is AvroReturnRefunded -> record.lines.map { it.toReturnLine() }.combine().map { lines ->
                ReturnRefunded(
                    orderId = OrderId(record.orderId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    returnId = ReturnId(record.returnId.toUuid()),
                    refundId = record.refundId,
                    lines
                )
            }
            is AvroReturnRefundFailed -> Ok(
                ReturnRefundFailed(
                    orderId = OrderId(record.orderId.toUuid()),
                    sequenceNumber = record.sequenceNumber,
                    createdAt = record.createdAt.toInstant(),
                    returnId = ReturnId(record.returnId.toUuid())
                )
            )
            else -> unknown(record)
        }
}

/**
 * Writes an order's line.
 *
 * @return the line's record
 */
internal fun OrderLine.toAvro(): AvroOrderLine =
    AvroOrderLine.newBuilder()
        .setProductId(productId.value.toAvro())
        .setSku(sku.value)
        .setTranslations(translations.toAvro())
        .setQuantity(quantity)
        .setUnitPrice(unitPrice.toAvro())
        .setPhoto(photo?.value?.toAvro())
        .build()

/**
 * Reads an order's line.
 *
 * @return the line, or an [EventDecodeFailed] if the domain refuses its SKU, text or price
 */
internal fun AvroOrderLine.toOrderLine(): Result<OrderLine, EventDecodeFailed> =
    zip({ sku.toSku() }, { translations.toTranslations() }, { unitPrice.toMoney() }) { sku, translations, unitPrice ->
        OrderLine(
            productId = ProductId(productId.toUuid()),
            sku,
            translations,
            quantity = quantity,
            unitPrice,
            photo = photo?.let { PhotoId(it.toUuid()) }
        )
    }

/**
 * Writes a return's line.
 *
 * @return the line's record
 */
internal fun ReturnLine.toAvro(): AvroReturnLine =
    AvroReturnLine.newBuilder()
        .setProductId(productId.value.toAvro())
        .setQuantity(quantity)
        .setUnitPrice(unitPrice.toAvro())
        .build()

/**
 * Reads a return's line.
 *
 * @return the line, or an [EventDecodeFailed] if the domain refuses its price
 */
internal fun AvroReturnLine.toReturnLine(): Result<ReturnLine, EventDecodeFailed> =
    unitPrice.toMoney().map { price -> ReturnLine(ProductId(productId.toUuid()), quantity, price) }
