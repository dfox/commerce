package io.dfox.commerce.api

import kotlin.uuid.Uuid
import io.dfox.commerce.domain.inventory.ReservationLine as DomainReservationLine

data class ReservationLine(val productId: Uuid, val quantity: Int)

fun DomainReservationLine.toApi(): ReservationLine = ReservationLine(productId = productId.value, quantity)
