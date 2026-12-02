package io.dfox.commerce

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.debug.CoroutineInfo
import kotlinx.coroutines.debug.DebugProbes
import kotlinx.coroutines.debug.State

/**
 * Shows where every coroutine is waiting, which `main` writes when the process gets SIGTRAP (`kill
 * -5`), so that a load test can see what slow requests wait on. A thread dump can't show that: a
 * coroutine waiting for a lock or a reply gives up its thread, so the threads look idle while
 * hundreds of requests queue. Coroutines waiting in the same place are counted together, most
 * first, since a dump taken under load would otherwise be thousands of lines. Keeping track of
 * every coroutine slows each one down a little, so `main` only installs this when
 * COMMERCE_DEBUG_PROBES is set.
 */
@OptIn(ExperimentalCoroutinesApi::class)
object CoroutineDump {

    /** Starts keeping track of coroutines, so that [summary] can say where they wait */
    fun install() {
        // Where each coroutine was started would cost a stack trace for every one, and where it waits is enough
        DebugProbes.enableCreationStackTraces = false
        DebugProbes.install()
    }

    /**
     * Reads how many coroutines there are in each state, and then where the suspended ones wait, most
     * first. Each place is the frame a coroutine is suspended in, followed by the application's own
     * frames below it, which say what it was doing. Needs [DebugProbes] to be installed.
     *
     * @return the summary, as lines of text
     */
    fun summary(): String {
        val coroutines = DebugProbes.dumpCoroutinesInfo()
        val states = State.entries.joinToString { state ->
            "${coroutines.count { it.state == state }} ${state.name.lowercase()}"
        }
        val places = coroutines
            .filter { it.state == State.SUSPENDED }
            .groupingBy(::placeOf)
            .eachCount()
            .entries
            .sortedByDescending { it.value }

        return buildString {
            appendLine("Coroutines: $states")
            places.forEach { (place, count) ->
                appendLine(
                    "%6d waiting in %s"
                        .format(
                            count,
                            place.firstOrNull() ?: "an unknown place"
                        )
                )
                place
                    .drop(1)
                    .forEach { frame ->
                        appendLine("         from $frame")
                    }
            }
        }
    }

    /** The frame [coroutine] is suspended in, and the application's frames below it */
    private fun placeOf(coroutine: CoroutineInfo): List<StackTraceElement> {
        val frames = coroutine.lastObservedStackTrace()
        val top = frames.take(1)
        return top + frames
            .drop(1)
            .filter { it.className.startsWith(APPLICATION_PACKAGE) }
    }

    private const val APPLICATION_PACKAGE = "io.dfox.commerce."
}
