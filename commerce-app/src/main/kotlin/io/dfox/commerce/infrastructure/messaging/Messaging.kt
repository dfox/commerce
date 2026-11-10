package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.MessagingStatus
import io.dfox.commerce.service.SubscriptionMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** Every subscription between contexts, so they can be started together and reported on */
class Messaging(private val subscriptions: List<Subscription<*>>) : SubscriptionMonitor {

    override suspend fun findStatus(): MessagingStatus = MessagingStatus(subscriptions.map { it.status() })

    fun launchIn(scope: CoroutineScope): List<Job> = subscriptions.map { it.launchIn(scope) }

    /**
     * Runs every subscription until none has anything left, for tests that need everything
     * settled. A record waiting to be tried again isn't ready, so it's left.
     */
    suspend fun runUntilSettled() {
        while (subscriptions.sumOf { it.runOnce().handled } > 0) {
            continue
        }
    }
}
