package io.dfox.commerce.domain.operations.deadletter

import kotlin.time.Instant

/** Whether a dead letter still needs a person, and what they decided if not */
sealed interface DeadLetterStatus {
    /** Set aside, until someone replays or dismisses it. A replay that fails leaves it waiting. */
    data object Waiting : DeadLetterStatus

    /** Handled when it was replayed at [at] */
    data class Replayed(val at: Instant) : DeadLetterStatus

    /** Set aside for good at [at], for [reason], without being handled */
    data class Dismissed(val reason: DismissalReason, val at: Instant) : DeadLetterStatus
}
