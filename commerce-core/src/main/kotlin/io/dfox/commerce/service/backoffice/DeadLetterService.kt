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
 *
 * @param deadLetterRepository where dead letters are saved
 * @param replayer what hands a record to its subscription again
 * @param serviceLog where errors and events are reported
 * @param clock the time, which tests set
 */
class DeadLetterService(
    private val deadLetterRepository: DeadLetterRepository,
    private val replayer: DeadLetterReplayer,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Records that a subscription gave up on a record.
     *
     * @param subscription the subscription
     * @param source the topic the record is in
     * @param position where it is in [source]
     * @param key the record's key
     * @param eventType the type of event it holds, or null if it couldn't be read
     * @param reason why the last attempt failed
     * @param attempts how many times the subscription tried it
     * @return the dead letter, or [DeadLetterServiceError.DeadLetterRefused] if it couldn't be
     * saved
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

    /**
     * Finds a page of the dead letters that are waiting, oldest first.
     *
     * @param after the place to start after, or null to start with the oldest
     * @return a page of dead letters, with where the next page starts
     */
    suspend fun findWaiting(after: DeadLetterCursor? = null): Page<DeadLetter, DeadLetterCursor> =
        deadLetterRepository.findWaiting(after = after, size = Page.SIZE)

    /**
     * Hands the dead letter's record to its subscription again. A replay that fails is recorded,
     * and the dead letter keeps waiting.
     *
     * @param id the dead letter's ID
     * @return the dead letter, replayed, or a [DeadLetterServiceError] saying why it wasn't, such
     * as [DeadLetterServiceError.ReplayFailed]
     */
    suspend fun replay(id: DeadLetterId): Result<DeadLetter, DeadLetterServiceError> = tryToReplay(id).publishError()

    /**
     * Replays every dead letter waiting from [subscription], oldest first, such as after an outage
     * or once a fix for why they failed is deployed. One that fails holds back the rest with its
     * key, so they're skipped, and stay waiting. What came of it is reported as well as returned.
     *
     * @param subscription the subscription
     * @return how many were replayed, failed again or were skipped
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

    /**
     * Sets a dead letter aside for good, without handling its record.
     *
     * @param id the dead letter's ID
     * @param reason why a person decided not to handle it
     * @return the dead letter, dismissed, or a [DeadLetterServiceError] saying why it can't be,
     * such as [DeadLetterServiceError.InvalidDismissalReason]
     */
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

    /** Replays the dead letter, if it's the first waiting with its key */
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

    /** The dead letter with [id] */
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

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, DeadLetterServiceError>.publishError(): Result<T, DeadLetterServiceError> =
        onErr { error -> serviceLog.recordError(error) }
}
