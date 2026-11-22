package io.dfox.commerce.service.backoffice

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapBoth
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.operations.deadletter.DeadLetter
import io.dfox.commerce.domain.operations.deadletter.DeadLetterCursor
import io.dfox.commerce.domain.operations.deadletter.DeadLetterError
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterNotFound
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayed
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.domain.operations.deadletter.DismissalReason
import io.dfox.commerce.domain.operations.deadletter.EarlierDeadLetterWaiting
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.backoffice.DeadLetterServiceError.*
import io.dfox.commerce.service.now
import io.dfox.commerce.validation.field
import kotlin.time.Instant

/**
 * Records what the subscriptions gave up on, and lets a person deal with each: replay it, which
 * hands its record to the subscription again, or dismiss it with a reason. Nothing is replayed on
 * its own, since a record that failed ten times would most likely fail again.
 *
 * A replay goes through the subscription's own handler, which checks the current state, as it
 * must for a record that arrives twice, so a record that no longer fits is refused rather than
 * applied. Nothing is undone or made up for here: if the business needs putting right, that's a
 * change of its own.
 */
class DeadLetterService(
    private val deadLetterRepository: DeadLetterRepository,
    private val replayer: DeadLetterReplayer,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Records that [subscription] gave up on the record at [position] in [source] after [attempts]
     * tries, for [reason]. [eventType] is null if the record couldn't be read.
     */
    suspend fun record(
        subscription: String,
        source: String,
        position: String,
        key: String,
        eventType: String?,
        reason: String,
        attempts: Int
    ): Result<DeadLetter, DeadLetterServiceError> {
        val event = DeadLetter.create(
            id = deadLetterRepository.newId(subscription),
            subscription,
            source,
            position,
            key,
            eventType,
            reason,
            attempts,
            at = clock()
        )
        return deadLetterRepository.save(event)
            .map { DeadLetter.applyCreate(event) }
            .mapError(::DeadLetterRefused)
            .publishError()
    }

    /** A page of the dead letters that are waiting, oldest first, after [after] or from the oldest */
    suspend fun findWaiting(after: DeadLetterCursor? = null): Page<DeadLetter, DeadLetterCursor> =
        deadLetterRepository.findWaiting(after = after, size = Page.SIZE)

    /**
     * Hands the dead letter's record to its subscription again. A replay that fails is recorded,
     * and the dead letter keeps waiting.
     */
    suspend fun replay(id: DeadLetterId): Result<DeadLetter, DeadLetterServiceError> = tryToReplay(id).publishError()

    /**
     * Replays every dead letter waiting from [subscription], oldest first, such as after an outage
     * or once a fix for why they failed is deployed. One that fails holds back the rest with its
     * key, so they're skipped, and stay waiting.
     */
    suspend fun replayWaiting(subscription: String): ReplayRunView {
        var run = ReplayRunView(replayed = 0, failed = 0, skipped = 0)
        var after: DeadLetterCursor? = null

        do {
            // Those replayed leave the list, but a place is still after the ones before it
            val page = deadLetterRepository.findWaiting(subscription, after, Page.SIZE)
            page.items.forEach { deadLetter ->
                run = when (tryToReplay(deadLetter.id).publishError().getError()) {
                    null -> run.copy(replayed = run.replayed + 1)
                    is ReplayFailed -> run.copy(failed = run.failed + 1)
                    else -> run.copy(skipped = run.skipped + 1)
                }
            }
            after = page.next
        } while (after != null)

        serviceLog.recordEvent(DeadLettersReplayed(clock(), subscription, run))

        return run
    }

    /** Sets the dead letter aside for good, for [reason], without handling its record */
    suspend fun dismiss(id: DeadLetterId, reason: String): Result<DeadLetter, DeadLetterServiceError> =
        field("reason", DismissalReason.of(reason))
            .mapError(::InvalidDismissalReason)
            .andThen { dismissal ->
                load(id).andThen { deadLetter ->
                    deadLetter.dismiss(dismissal, clock())
                        .mapError(::DeadLetterRefused)
                        .andThen { event -> save(deadLetter, event) }
                }
            }
            .publishError()

    private suspend fun tryToReplay(id: DeadLetterId): Result<DeadLetter, DeadLetterServiceError> =
        load(id).andThen { deadLetter ->
            // Handled first, so that one that's closed, or waiting behind another, isn't handed over
            deadLetter.replayed(clock())
                .andThen { replayed -> isFirstWaiting(deadLetter).map { replayed } }
                .mapError(::DeadLetterRefused)
                .andThen { replayed -> replay(deadLetter, replayed) }
        }

    /**
     * Whether [deadLetter] is the oldest waiting with its key from its subscription. Records with
     * the same key are handled in order, so a later one mustn't be handled before an earlier one.
     */
    private suspend fun isFirstWaiting(deadLetter: DeadLetter): Result<Unit, DeadLetterError> {
        val oldest = deadLetterRepository.findOldestWaiting(deadLetter.subscription, deadLetter.key)
        return if (oldest == null || oldest.id == deadLetter.id) {
            Ok(Unit)
        } else {
            Err(EarlierDeadLetterWaiting(oldest.id))
        }
    }

    /** Hands the record over, and records what came of it */
    private suspend fun replay(
        deadLetter: DeadLetter,
        replayed: DeadLetterReplayed
    ): Result<DeadLetter, DeadLetterServiceError> =
        replayer.replay(deadLetter).mapBoth(
            success = { save(deadLetter, replayed) },
            failure = { failure ->
                deadLetter.replayFailed(failure.reason, clock())
                    .mapError(::DeadLetterRefused)
                    .andThen { event -> save(deadLetter, event) }
                    .andThen { stillWaiting ->
                        Err(ReplayFailed(stillWaiting, failure.reason))
                    }
            }
        )

    private suspend fun load(id: DeadLetterId): Result<DeadLetter, DeadLetterServiceError> =
        deadLetterRepository.findDeadLetter(id).toResultOr { DeadLetterRefused(DeadLetterNotFound(id)) }

    /** Saves [event], unless something else changed the dead letter since it was read */
    private suspend fun save(
        deadLetter: DeadLetter,
        event: DeadLetterEvent
    ): Result<DeadLetter, DeadLetterServiceError> =
        deadLetterRepository.save(event)
            .map { deadLetter.applyEvent(event) }
            .mapError(::DeadLetterRefused)

    private suspend fun <T> Result<T, DeadLetterServiceError>.publishError(): Result<T, DeadLetterServiceError> =
        onErr { error -> serviceLog.recordError(error) }
}
