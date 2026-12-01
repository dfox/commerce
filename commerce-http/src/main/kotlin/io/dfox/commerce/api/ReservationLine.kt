package io.dfox.commerce.api

import kotlin.uuid.Uuid
import io.dfox.commerce.domain.inventory.ReservationLine as DomainReservationLine

/**
 * How much of one product a reservation holds.
 *
 * @property productId the product
 * @property quantity how many
 */
data class ReservationLine(val productId: Uuid, val quantity: Int)

/**
 * Maps one of a reservation's lines for clients.
 *
 * @return its [ReservationLine]
 */
fun DomainReservationLine.toApi(): ReservationLine = ReservationLine(productId = productId.value, quantity)
