package io.dfox.commerce

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Rules about the code itself, which the compiler can't check */
class SourceRulesTest {

    /**
     * Calling unwrap means that the caller knows a result can't be an error, which is knowledge
     * that belongs with the type. Seeding in Dependencies is allowed for now.
     */
    @Test
    fun testMainCodeDoesNotUnwrapResults() {
        val allowed = setOf("Dependencies.kt")
        val sources = mainSources()
        assertTrue(sources.isNotEmpty(), "No main sources found")

        val offenders = sources
            .filter { it.name !in allowed }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if ("unwrap(" in line) "${file.path}:${index + 1}" else null
                }
            }
            .toList()

        assertEquals(emptyList(), offenders)
    }

    /** The Kotlin files of every module's main code, which the build says where to find */
    private fun mainSources(): List<File> {
        val root = File(System.getProperty("commerce.rootDir") ?: error("commerce.rootDir isn't set"))
        return root.listFiles().orEmpty()
            .map { module -> File(module, "src/main/kotlin") }
            .filter { it.isDirectory }
            .flatMap { dir -> dir.walk().filter { it.isFile && it.extension == "kt" } }
    }
}
