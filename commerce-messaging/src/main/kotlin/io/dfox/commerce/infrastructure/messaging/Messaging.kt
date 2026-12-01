package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.service.MessagingStatus
import io.dfox.commerce.service.SubscriptionMonitor
import io.dfox.commerce.service.SubscriptionStatus
import io.dfox.commerce.service.backoffice.DeadLetterReplayer
import io.dfox.commerce.service.backoffice.ReplayFailure
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.TimeSource

/**
 * Every subscription between contexts, so they can be started together, reported on with how many
 * of their dead letters are waiting, and handed a dead letter to replay.
 *
 * @param subscriptions the subscriptions
 * @param deadLetters the dead letters, which are counted for each subscription
 */
class Messaging(
    private val subscriptions: List<Subscription<*>>,
    private val deadLetters: DeadLetterRepository
) : SubscriptionMonitor, DeadLetterReplayer {

    private companion object {
        // Longer than a record takes to reach a reader, and far shorter than a retry waits by default
        val SETTLED_AFTER = 150.milliseconds
        val SETTLE_POLL = 5.milliseconds
    }

    /** Finds each subscription's progress through its log, and how many of its dead letters are waiting */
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

    /**
     * Hands [deadLetter] to the subscription that gave up on it, or fails if there's none by that
     * name, since a later version can rename or remove a subscription and leave its dead letters
     * behind.
     */
    override suspend fun replay(deadLetter: DeadLetter): Result<Unit, ReplayFailure> =
        subscriptions.firstOrNull { it.name == deadLetter.subscription }
            .toResultOr { ReplayFailure("No subscription is named ${deadLetter.subscription}") }
            .andThen { it.replay(deadLetter.position) }

    /**
     * Starts every subscription, each in its own coroutine.
     *
     * @param scope the scope they run in, until it's cancelled
     * @return each subscription's job
     */
    fun launchIn(scope: CoroutineScope): List<Job> = subscriptions.map { it.launchIn(scope) }

    /**
     * Runs every subscription until none has a backlog, for tests that need everything settled.
     * A poll can come back empty while records are still on their way, so it goes by the backlog
     * rather than by a run that handled nothing. A record waiting to be tried again isn't ready,
     * so a backlog that stays the same for [SETTLED_AFTER] is left.
     */
    suspend fun runUntilSettled() {
        var backlog = -1L
        var sameSince = TimeSource.Monotonic.markNow()
        while (true) {
            val handled = subscriptions.sumOf { it.runOnce().handled }
            val left = subscriptions.sumOf { it.progress().backlog }
            if (left == 0L) {
                return
            }
            if (handled > 0 || left != backlog) {
                backlog = left
                sameSince = TimeSource.Monotonic.markNow()
            }
            else if (sameSince.elapsedNow() >= SETTLED_AFTER) {
                return
            }
            else {
                delay(SETTLE_POLL)
            }
        }
    }
}
