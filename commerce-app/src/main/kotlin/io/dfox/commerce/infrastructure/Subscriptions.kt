package io.dfox.commerce.infrastructure

import io.dfox.commerce.service.SubscriptionMonitor
import io.dfox.commerce.service.SubscriptionStatus
import io.dfox.commerce.service.ServiceEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.merge

/** Every subscription between contexts, so they can be started together and reported on */
class Subscriptions(private val all: List<Subscription<*>>) : SubscriptionMonitor {

    override suspend fun findStatuses(): List<SubscriptionStatus> = all.map { it.status() }

    /** Every subscription's handlers that threw and events that were parked */
    val problems: Flow<ServiceEvent> = merge(*all.map { it.problems }.toTypedArray())

    fun launchIn(scope: CoroutineScope): List<Job> = all.map { it.launchIn(scope) }

    /** Runs each once, in order, until none has anything left, for tests that need everything settled */
    suspend fun runUntilSettled() {
        while (all.sumOf { it.runOnce().handled } > 0) {
            continue
        }
    }
}
