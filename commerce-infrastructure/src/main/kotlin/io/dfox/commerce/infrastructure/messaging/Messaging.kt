package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.infrastructure.operations.deadletter.EventSourcedDeadLetterRepository
import io.dfox.commerce.service.MessagingStatus
import io.dfox.commerce.service.SubscriptionMonitor
import io.dfox.commerce.service.SubscriptionStatus
import io.dfox.commerce.service.backoffice.DeadLetterReplayer
import io.dfox.commerce.service.backoffice.ReplayFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job

/**
 * Every subscription between contexts, so they can be started together, reported on with how many
 * of their [deadLetters] are waiting, and handed a dead letter to replay
 */
class Messaging(
    private val subscriptions: List<Subscription<*>>,
    private val deadLetters: DeadLetterRepository = EventSourcedDeadLetterRepository()
) : SubscriptionMonitor, DeadLetterReplayer {

    override suspend fun findStatus(): MessagingStatus {
        val waiting = deadLetters.countWaiting()
        return MessagingStatus(
            subscriptions.map { subscription ->
                val progress = subscription.progress()
                SubscriptionStatus(
                    subscription.name,
                    source = subscription.source,
                    backlog = progress.backlog,
                    deadLetters = waiting[subscription.name] ?: 0,
                    lastError = progress.lastError,
                    partitions = progress.partitions
                )
            }
        )
    }

    // A subscription can be renamed or removed by a later version, leaving its dead letters behind
    override suspend fun replay(deadLetter: DeadLetter): Result<Unit, ReplayFailure> =
        subscriptions.firstOrNull { it.name == deadLetter.subscription }
            ?.replay(deadLetter.position)
            ?: Err(ReplayFailure("No subscription is named ${deadLetter.subscription}"))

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
