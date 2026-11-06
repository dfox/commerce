package io.dfox.commerce.infrastructure

import io.dfox.commerce.service.ServiceEvent
import io.dfox.commerce.service.eventFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch
import kotlin.time.Duration

/** Calls [run] on a timer and publishes the events it returns. */
class PeriodicJob(
    private val interval: Duration,
    private val run: suspend () -> List<ServiceEvent>
) {
    private val _events = eventFlow<ServiceEvent>()

    val events: SharedFlow<ServiceEvent> = _events.asSharedFlow()

    /** Runs after every interval, until [scope] is cancelled */
    fun launchIn(scope: CoroutineScope): Job = scope.launch(Dispatchers.Default) {
        while (true) {
            delay(interval)
            run().forEach { event ->
                val _ = _events.tryEmit(event)
            }
        }
    }
}
