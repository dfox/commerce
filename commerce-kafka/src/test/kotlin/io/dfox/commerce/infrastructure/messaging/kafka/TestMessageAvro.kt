package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.messaging.EventDecodeFailed
import io.dfox.commerce.infrastructure.messaging.TestMessage
import org.apache.avro.specific.SpecificRecord
import io.dfox.commerce.avro.test.TestMessage as AvroTestMessage

/** The contract tests' message, as Avro */
internal object TestMessageAvro : AvroMapping<TestMessage> {

    override fun toAvro(event: TestMessage): SpecificRecord =
        AvroTestMessage.newBuilder()
            .setKey(event.key)
            .setText(event.text)
            .build()

    override fun fromAvro(record: Any): Result<TestMessage, EventDecodeFailed> =
        when (record) {
            is AvroTestMessage -> Ok(TestMessage(record.key, record.text))
            else -> unknown(record)
        }
}
