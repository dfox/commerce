package io.dfox.commerce.service.backoffice

import io.dfox.commerce.service.ServiceEvent
import kotlin.time.Instant

/** Something the dead letter service did, which it reports to its [io.dfox.commerce.service.ServiceLog] */
sealed interface DeadLetterServiceEvent : ServiceEvent

/**
 * Every dead letter waiting from a subscription was replayed, oldest first.
 *
 * @property subscription the subscription
 * @property run what came of it
 */
data class DeadLettersReplayed(
    override val createdAt: Instant,
    val subscription: String,
    val run: ReplayRunView
): DeadLetterServiceEvent
