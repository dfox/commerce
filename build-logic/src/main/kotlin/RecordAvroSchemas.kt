import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.node.ArrayNode
import org.apache.avro.Schema
import org.apache.avro.SchemaNormalization
import org.apache.avro.idl.IdlReader
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.TaskAction

/**
 * Adds each record's schema in the Avro IDL in [source] to its history in [history], one file per
 * record, such as `io.dfox.commerce.avro.sales.SaleRecorded.json`, holding every version it has
 * had. Events are kept for good, so a reader needs every schema they were ever written with. It's
 * run by hand, since recording a schema is deciding that it's released.
 */
abstract class RecordAvroSchemas : DefaultTask() {
    @get:InputDirectory
    abstract val source: DirectoryProperty

    @get:OutputDirectory
    abstract val history: DirectoryProperty

    @TaskAction
    fun record() {
        val json = ObjectMapper()
        val schemas = source.asFileTree.matching { include("**/*.avdl") }.files.sorted()
            .flatMap { file -> IdlReader().parse(file.toPath()).namedSchemas.values }
            .filter { it.type == Schema.Type.RECORD }
            .distinctBy { it.fullName }
        schemas.forEach { schema ->
            val file = history.get().file("${schema.fullName}.json").asFile
            val versions = if (file.exists()) json.readTree(file) as ArrayNode else json.createArrayNode()
            val known = versions.map { SchemaNormalization.parsingFingerprint64(Schema.Parser().parse(it.toString())) }
            if (SchemaNormalization.parsingFingerprint64(schema) !in known) {
                versions.add(json.readTree(schema.toString()))
                json.writerWithDefaultPrettyPrinter().writeValue(file, versions)
                logger.lifecycle("Recorded a new version of ${schema.fullName}")
            }
        }
    }
}
