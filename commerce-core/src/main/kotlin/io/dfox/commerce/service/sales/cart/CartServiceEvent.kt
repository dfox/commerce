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

/**
 * A run of [CartService.expireCarts] found anonymous shoppers whose cart had gone without them
 * leaving, and had them leave.
 *
 * @property left how many
 */
data class ShoppersLeft(
    override val createdAt: Instant,
    val left: Int
): CartServiceEvent
