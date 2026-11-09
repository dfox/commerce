package io.dfox.commerce.service.backoffice

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

sealed interface AdminServiceEvent : ServiceEvent

/** The sales were thrown away and built again from [orders] orders' events */
data class SalesRebuilt(
    override val createdAt: Instant,
    val orders: Int
): AdminServiceEvent
