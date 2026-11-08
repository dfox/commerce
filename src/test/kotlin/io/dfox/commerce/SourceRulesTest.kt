package io.dfox.commerce

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals

/** Rules about the code itself, which the compiler can't check */
class SourceRulesTest {

    /**
     * Calling unwrap means that the caller knows a result can't be an error, which is knowledge
     * that belongs with the type. Seeding in Dependencies is allowed for now.
     */
    @Test
    fun testMainCodeDoesNotUnwrapResults() {
        val allowed = setOf("Dependencies.kt")
        val offenders = File("src/main/kotlin").walk()
            .filter { it.isFile && it.extension == "kt" && it.name !in allowed }
            .flatMap { file ->
                file.readLines().mapIndexedNotNull { index, line ->
                    if ("unwrap(" in line) "${file.path}:${index + 1}" else null
                }
            }
            .toList()

        assertEquals(emptyList(), offenders)
    }
}
