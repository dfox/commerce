package io.dfox.commerce.service.sales.cart

import kotlin.time.Instant
import io.dfox.commerce.service.ServiceEvent

/** Something the cart service did, which it reports to its [io.dfox.commerce.service.ServiceLog] */
sealed interface CartServiceEvent : ServiceEvent

/**
 * A run of [CartService.expireCarts] expired some carts.
 *
 * @property expired how many
 */
data class CartsExpired(
    override val createdAt: Instant,
    val expired: Int
): CartServiceEvent
