import org.apache.avro.compiler.specific.SpecificCompiler
import org.apache.avro.generic.GenericData
import org.apache.avro.idl.IdlReader
import org.gradle.api.DefaultTask
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * Writes a Java class for every record and enum declared in the Avro IDL files in [source]. It
 * calls Avro's own compiler rather than a plugin, since this is all a plugin would do.
 */
@CacheableTask
abstract class GenerateAvro : DefaultTask() {
    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val source: DirectoryProperty

    @get:OutputDirectory
    abstract val output: DirectoryProperty

    @TaskAction
    fun generate() {
        val destination = output.get().asFile
        destination.deleteRecursively()
        // Each file is read on its own, so one that imports a shared file gets its own copy of its types
        val schemas = source.asFileTree.matching { include("**/*.avdl") }.files.sorted()
            .flatMap { file -> IdlReader().parse(file.toPath()).namedSchemas.values }
            .distinctBy { it.fullName }
        schemas.forEach { schema ->
            SpecificCompiler(schema).apply {
                setStringType(GenericData.StringType.String)
                isCreateSetters = false
            }.compileToDestination(null, destination)
        }
    }
}
