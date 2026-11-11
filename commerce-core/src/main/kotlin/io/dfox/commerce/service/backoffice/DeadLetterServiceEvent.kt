package io.dfox.commerce.service.backoffice

import io.dfox.commerce.service.ServiceEvent
import kotlin.time.Instant

sealed interface DeadLetterServiceEvent : ServiceEvent

/** Every dead letter waiting from [subscription] was replayed, oldest first, with what came of it */
data class DeadLettersReplayed(
    override val createdAt: Instant,
    val subscription: String,
    val run: ReplayRunView
): DeadLetterServiceEvent
