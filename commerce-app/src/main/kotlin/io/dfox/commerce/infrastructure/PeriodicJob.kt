package io.dfox.commerce.infrastructure

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.time.Duration

class PeriodicJob(
    private val interval: Duration,
    private val run: suspend () -> Unit
) {
    fun launchIn(scope: CoroutineScope): Job =
        scope.launch(Dispatchers.Default) {
            while (true) {
                delay(interval)
                run()
            }
        }
}
