package io.dfox.commerce.service.sales.order

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

sealed interface ReturnServiceEvent : ServiceEvent

/** A run picked up returns that had stopped part way, and [finished] of them got to the end */
data class ReturnsResumed(
    override val createdAt: Instant,
    val resumed: Int,
    val finished: Int
): ReturnServiceEvent
