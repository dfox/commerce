package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericRecord
import org.apache.avro.message.BinaryMessageEncoder
import org.apache.kafka.common.header.Headers
import org.apache.kafka.common.header.internals.RecordHeaders
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.dfox.commerce.avro.test.TestMessage as AvroTestMessage

class AvroCodecTest {

    private val message = AvroTestMessage.newBuilder().setKey("a").setText("a1").build()

    private fun headersNaming(type: String) = RecordHeaders().add(AvroCodec.TYPE_HEADER, type.toByteArray())

    private fun reasonFor(headers: Headers, bytes: ByteArray): String =
        assertNotNull(AvroCodec.decode(headers, bytes).getError()).reason

    @Test
    fun testARecordIsReadBackAsTheClassItsHeaderNames() {
        val headers = RecordHeaders()

        val bytes = AvroCodec.encode(message, headers)

        assertEquals(AvroTestMessage::class.java.name, String(headers.lastHeader(AvroCodec.TYPE_HEADER).value()))
        assertEquals(message, AvroCodec.decode(headers, bytes).unwrap())
    }

    @Test
    fun testARecordNamingNoTypeCantBeRead() {
        val bytes = AvroCodec.encode(message, RecordHeaders())

        assertEquals("Can't be read: no ${AvroCodec.TYPE_HEADER} header", reasonFor(RecordHeaders(), bytes))
    }

    @Test
    fun testARecordNamingAClassOutsideTheEventsCantBeRead() {
        val bytes = AvroCodec.encode(message, RecordHeaders())

        assertEquals("Can't be read: unknown type java.lang.Runtime", reasonFor(headersNaming("java.lang.Runtime"), bytes))
    }

    @Test
    fun testARecordWrittenWithASchemaTheReaderDoesntHaveCantBeRead() {
        // TestMessage as a newer writer might have it, with a field this reader has never seen
        val newer = SchemaBuilder.record(AvroTestMessage.`SCHEMA$`.fullName).fields()
            .requiredString("key")
            .requiredString("text")
            .requiredInt("priority")
            .endRecord()
        val record: GenericRecord = GenericData.Record(newer).apply {
            put("key", "a")
            put("text", "a1")
            put("priority", 1)
        }
        val buffer = BinaryMessageEncoder<GenericRecord>(GenericData.get(), newer).encode(record)
        val bytes = ByteArray(buffer.remaining()).also { buffer.get(it) }

        val reason = reasonFor(headersNaming(AvroTestMessage::class.java.name), bytes)

        assertTrue(reason.startsWith("Can't be read as ${AvroTestMessage::class.java.name}"), reason)
    }
}
