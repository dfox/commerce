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
    fun testARecordIsReadBackAsTheClassItsTypeNames() {
        assertEquals(type, AvroCodec.typeOf(message))
        assertEquals(message, AvroCodec.decode(type, AvroCodec.encode(message)).unwrap())
    }

    @Test
    fun testARecordNamingAClassOutsideTheEventsCantBeRead() {
        assertEquals("Can't be read: unknown type java.lang.Runtime", reasonFor("java.lang.Runtime", AvroCodec.encode(message)))
    }

    @Test
    fun testAValueForAStoreCarriesItsTypeWithIt() {
        assertEquals(message, AvroCodec.decodeValue(AvroCodec.encodeValue(message)).unwrap())
    }

    @Test
    fun testAValueWithNoTypeInFrontCantBeRead() {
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
    fun testARecordWrittenWithASchemaTheReaderDoesntHaveCantBeRead() {
        // A newer writer's version, with a field this reader has never seen
        val reason = reasonFor(type, writtenWithAnotherVersion("region"))

        assertTrue(reason.startsWith("Can't be read as $type"), reason)
    }

    @Test
    fun testARecordWrittenWithAnEarlierRecordedVersionIsReadAsTheCurrentOne() {
        // The test history has a version with a priority, which the current one dropped
        assertEquals(message, AvroCodec.decode(type, writtenWithAnotherVersion("priority")).unwrap())
    }
}
