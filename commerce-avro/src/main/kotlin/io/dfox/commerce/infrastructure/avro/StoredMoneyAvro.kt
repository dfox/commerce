package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Money
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.Money as AvroMoney

/** The mapping for an amount on its own, written as the record that events share */
object StoredMoneyAvro : StoredMapping<Money> {

    override fun toAvro(value: Money): SpecificRecord = value.toAvro()

    override fun fromAvro(record: Any): Result<Money, EventDecodeFailed> =
        when (record) {
            is AvroMoney -> record.toMoney()
            else -> unknown(record)
        }
}
