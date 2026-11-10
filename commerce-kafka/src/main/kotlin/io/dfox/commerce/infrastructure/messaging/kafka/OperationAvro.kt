package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.OperationRecord
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.operations.OperationRecord as AvroOperationRecord

/** What services report, already written as JSON, so one schema covers every kind */
internal object OperationAvro : AvroMapping<OperationRecord> {

    override fun toAvro(event: OperationRecord): SpecificRecord =
        AvroOperationRecord.newBuilder()
            .setType(event.type)
            .setLevel(event.level)
            .setSource(event.source)
            .setPayload(event.payload)
            .setStackTrace(event.stackTrace)
            .build()

    override fun fromAvro(record: Any): Result<OperationRecord, EventDecodeFailed> =
        when (record) {
            is AvroOperationRecord -> Ok(
                OperationRecord(
                    type = record.type,
                    level = record.level,
                    source = record.source,
                    payload = record.payload,
                    stackTrace = record.stackTrace
                )
            )
            else -> unknown(record)
        }
}
