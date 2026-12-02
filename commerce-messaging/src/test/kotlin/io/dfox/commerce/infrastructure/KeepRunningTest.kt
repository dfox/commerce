package io.dfox.commerce.infrastructure

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration

class KeepRunningTest {

    @Test
    fun `a report that throws is dropped and the step runs again`() = runBlocking {
        var steps = 0

        val _ = assertFailsWith<CancellationException> {
            keepRunning(Duration.ZERO, report = { throw IllegalStateException("Log down") }) {
                steps++
                if (steps == 1) throw IllegalStateException("Broker restarting") else throw CancellationException("Stopped")
            }
        }

        assertEquals(2, steps)
    }

    @Test
    fun `a report that is cancelled stops it`() = runBlocking {
        var steps = 0

        val _ = assertFailsWith<CancellationException> {
            keepRunning(Duration.ZERO, report = { throw CancellationException("Stopped") }) {
                steps++
                throw IllegalStateException("Broker restarting")
            }
        }

        assertEquals(1, steps)
    }
}
