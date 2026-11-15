package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.infrastructure.messaging.SaveTimings.Step
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds

class SaveTimingsTest {

    /** The table's row for [step] of [log], split into its label and numbers */
    private fun rowOf(table: String, log: String, step: Step): List<String>? =
        table.lines()
            .firstOrNull { line -> line.startsWith("$log ") && step.label in line }
            ?.substringAfter(step.label)
            ?.trim()
            ?.split(Regex(" +"))

    @Test
    fun testAPercentileIsAtMostAFifthAboveTheTrueTime() {
        val timings = SaveTimings()
        (1..100).forEach { ms -> timings.record("carts", Step.LOCK, ms.milliseconds) }

        val (count, p50, p95, p99, max) = rowOf(timings.take(), "carts", Step.LOCK)!!

        assertEquals("100", count)
        assertTrue(p50.toDouble() in 50.0..60.0, p50)
        assertTrue(p95.toDouble() in 95.0..100.0, p95)
        assertTrue(p99.toDouble() in 99.0..100.0, p99)
        assertEquals("100", max)
    }

    @Test
    fun testEachStepOfEachTopicHasARowOfItsOwn() {
        val timings = SaveTimings()
        timings.record("carts", Step.WRITE, 4.milliseconds)
        timings.record("orders", Step.WRITE, 4.milliseconds)
        timings.record("carts", Step.LOCK, 1.milliseconds)

        val table = timings.take()

        assertEquals("1", rowOf(table, "carts", Step.WRITE)?.first())
        assertEquals("1", rowOf(table, "orders", Step.WRITE)?.first())
        assertEquals("1", rowOf(table, "carts", Step.LOCK)?.first())
        assertEquals(null, rowOf(table, "orders", Step.LOCK))
    }

    @Test
    fun testTakingTheTimesStartsCountingAgain() {
        val timings = SaveTimings()
        timings.record("carts", Step.LOCK, 1.milliseconds)
        val _ = timings.take()
        timings.record("carts", Step.LOCK, 2.milliseconds)

        assertEquals(listOf("1", "2.0", "2.0", "2.0", "2.0"), rowOf(timings.take(), "carts", Step.LOCK))
    }
}
