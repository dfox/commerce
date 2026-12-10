package io.dfox.commerce.infrastructure.avro

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import org.apache.avro.SchemaBuilder
import org.apache.avro.generic.GenericData
import org.apache.avro.generic.GenericRecord
import org.apache.avro.message.BinaryMessageEncoder
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue
import io.dfox.commerce.avro.test.TestMessage as AvroTestMessage

class AvroCodecTest {

    private val message = AvroTestMessage.newBuilder().setKey("a").setText("a1").build()

    private val type = AvroTestMessage::class.java.name

    private fun reasonFor(type: String, bytes: ByteArray): String =
        assertNotNull(AvroCodec.decode(type, bytes).getError()).reason

    @Test
    fun `a record is read back as the class its type names`() {
        assertEquals(type, AvroCodec.typeOf(message))
        assertEquals(message, AvroCodec.decode(type, AvroCodec.encode(message)).unwrap())
    }

    @Test
    fun `a record naming a class outside the events can't be read`() {
        assertEquals("Can't be read: unknown type java.lang.Runtime", reasonFor("java.lang.Runtime", AvroCodec.encode(message)))
    }

    @Test
    fun `a type among the events that is not a record or does not exist can't be read`() {
        listOf("io.dfox.commerce.avro.checkouts.EndReason", "io.dfox.commerce.avro.NoSuchRecord").forEach { type ->
            assertEquals("Can't be read: unknown type $type", reasonFor(type, AvroCodec.encode(message)))
        }
    }

    @Test
    fun `a type whose class fails as it's loaded can't be read`() {
        val type = "io.dfox.commerce.avro.test.FailingRecord"

        assertEquals("Can't be read: unknown type $type", reasonFor(type, AvroCodec.encode(message)))
    }

    @Test
    fun `a value for a store carries its type with it`() {
        assertEquals(message, AvroCodec.decodeValue(AvroCodec.encodeValue(message)).unwrap())
    }

    @Test
    fun `a value with no type in front can't be read`() {
        assertEquals(
            "Can't be read: no type before the bytes",
            assertNotNull(AvroCodec.decodeValue(byteArrayOf(1, 2, 3)).getError()).reason
        )
    }

    /** "a1" under key "a", written with a version of TestMessage that also has the int field [extra] */
    private fun writtenWithAnotherVersion(extra: String): ByteArray {
        val other = SchemaBuilder.record(AvroTestMessage.`SCHEMA$`.fullName).fields()
            .requiredString("key")
            .requiredString("text")
            .requiredInt(extra)
            .endRecord()
        val record: GenericRecord = GenericData.Record(other).apply {
            put("key", "a")
            put("text", "a1")
            put(extra, 1)
        }
        val buffer = BinaryMessageEncoder<GenericRecord>(GenericData.get(), other).encode(record)
        return ByteArray(buffer.remaining()).also { buffer.get(it) }
    }

    @Test
    fun `a record written with a schema the reader doesn't have can't be read`() {
        // A newer writer's version, with a field this reader has never seen
        val reason = reasonFor(type, writtenWithAnotherVersion("region"))

        assertTrue(reason.startsWith("Can't be read as $type"), reason)
    }

    @Test
    fun `a record written with an earlier recorded version is read as the current one`() {
        // The test history has a version with a priority, which the current one dropped
        assertEquals(message, AvroCodec.decode(type, writtenWithAnotherVersion("priority")).unwrap())
    }
}
