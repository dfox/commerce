package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.payments.published.RefundSucceeded
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.payments.RefundRejected as AvroRefundRejected
import io.dfox.commerce.avro.payments.RefundSucceeded as AvroRefundSucceeded

/** Payments' integration events, which other contexts read */
internal object PaymentsAvro : AvroMapping<PaymentsIntegrationEvent> {

    override fun toAvro(event: PaymentsIntegrationEvent): SpecificRecord =
        when (event) {
            is RefundSucceeded -> AvroRefundSucceeded.newBuilder()
                .setReference(event.reference)
                .setRefundId(event.refundId)
                .setAmount(event.amount.toAvro())
                .build()
            is RefundRejected -> AvroRefundRejected.newBuilder()
                .setReference(event.reference)
                .build()
        }

    override fun fromAvro(record: Any): Result<PaymentsIntegrationEvent, EventDecodeFailed> =
        when (record) {
            is AvroRefundSucceeded ->
                record.amount.toMoney().map { amount -> RefundSucceeded(record.reference, record.refundId, amount) }
            is AvroRefundRejected -> Ok(RefundRejected(record.reference))
            else -> unknown(record)
        }
}
