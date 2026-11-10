package io.dfox.commerce.infrastructure.messaging.kafka

import com.fasterxml.jackson.databind.ObjectMapper
import org.apache.avro.Schema
import org.apache.avro.SchemaCompatibility
import org.apache.avro.SchemaNormalization
import org.apache.avro.idl.IdlReader
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The topics keep every event for good, so every schema an event was written with must stay
 * readable. These check the IDL against the history that `recordSchemas` keeps.
 */
class SchemaHistoryTest {

    // Tests run in the module's directory
    private val current: List<Schema> =
        File("src/main/avro").walk().filter { it.extension == "avdl" }.sorted()
            .flatMap { file -> IdlReader().parse(file.toPath()).namedSchemas.values }
            .filter { it.type == Schema.Type.RECORD }
            .distinctBy { it.fullName }
            .toList()

    private fun historyOf(schema: Schema): List<Schema> {
        val file = File("src/main/resources/avro-history/${schema.fullName}.json")
        return if (file.exists()) ObjectMapper().readTree(file).map { Schema.Parser().parse(it.toString()) } else emptyList()
    }

    @Test
    fun testEveryCurrentSchemaIsInItsHistory() {
        current.forEach { schema ->
            val recorded = historyOf(schema).map { SchemaNormalization.parsingFingerprint64(it) }
            assertTrue(
                SchemaNormalization.parsingFingerprint64(schema) in recorded,
                "${schema.fullName} has changed since it was recorded, so records written with it couldn't be read later. " +
                    "Once the change is ready, run ./gradlew :commerce-kafka:recordSchemas"
            )
        }
    }

    @Test
    fun testTheCurrentSchemaCanReadEveryEarlierVersion() {
        current.forEach { schema ->
            historyOf(schema).forEach { earlier ->
                val result = SchemaCompatibility.checkReaderWriterCompatibility(schema, earlier).result
                assertEquals(
                    SchemaCompatibility.SchemaCompatibilityType.COMPATIBLE,
                    result.compatibility,
                    "${schema.fullName} can't read records written with an earlier version: ${result.incompatibilities}. " +
                        "Give a new field a default, rather than removing or retyping one"
                )
            }
        }
    }
}
