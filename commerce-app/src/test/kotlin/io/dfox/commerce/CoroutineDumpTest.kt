package io.dfox.commerce

import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.debug.DebugProbes
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.jupiter.api.parallel.Isolated
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertContains

// Run alone, since the probes see every coroutine in the JVM, and another test's would be counted too
@Isolated
@OptIn(ExperimentalCoroutinesApi::class)
class CoroutineDumpTest {

    @Test
    fun `coroutines waiting in the same place are counted together`() {
        CoroutineDump.install()
        try {
            runBlocking {
                val mutex = Mutex(locked = true)
                // Each runs until it waits for the lock, so all three are waiting when the summary is taken
                val waiting = List(3) { launch(start = CoroutineStart.UNDISPATCHED) { waitFor(mutex) } }
                val summary = CoroutineDump.summary()
                mutex.unlock()
                waiting.joinAll()

                // Where each started would cost a stack trace for every coroutine
                assertFalse(DebugProbes.enableCreationStackTraces)
                assertContains(summary, "3 suspended")
                assertContains(summary, "3 waiting in io.dfox.commerce.CoroutineDumpTest.waitFor")
            }
        }
        finally {
            DebugProbes.uninstall()
            DebugProbes.enableCreationStackTraces = true
        }
    }

    private suspend fun waitFor(mutex: Mutex) = mutex.withLock { }
}
