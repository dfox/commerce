package io.dfox.commerce.service.backoffice

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

/** Something the admin service did, which it reports to its [io.dfox.commerce.service.ServiceLog] */
sealed interface AdminServiceEvent : ServiceEvent

/**
 * The sales were thrown away and built again from sales' log.
 *
 * @property orders how many orders they counted
 */
data class SalesRebuilt(
    override val createdAt: Instant,
    val orders: Int
): AdminServiceEvent

/**
 * The product search was written again from the products topic.
 *
 * @property products how many products it holds
 */
data class SearchRebuilt(
    override val createdAt: Instant,
    val products: Int
): AdminServiceEvent
