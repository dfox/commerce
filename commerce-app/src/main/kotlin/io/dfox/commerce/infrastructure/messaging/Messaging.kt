package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.MessagingStatus
import io.dfox.commerce.service.SubscriptionMonitor
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/** Every relay and subscription between contexts, so they can be started together and reported on */
class Messaging(
    private val relays: List<OutboxRelay<*>>,
    private val subscriptions: List<Subscription<*>>
) : SubscriptionMonitor {

    override suspend fun findStatus(): MessagingStatus =
        MessagingStatus(relays.map { it.status() }, subscriptions.map { it.status() })

    fun launchIn(scope: CoroutineScope): List<Job> =
        relays.map { it.launchIn(scope) } + subscriptions.map { it.launchIn(scope) }

    /**
     * Runs every relay and subscription until none has anything left, for tests that need
     * everything settled. A record waiting to be tried again isn't ready, so it's left.
     */
    suspend fun runUntilSettled() {
        while (relays.sumOf { it.runOnce() } + subscriptions.sumOf { it.runOnce().handled } > 0) {
            continue
        }
    }
}
