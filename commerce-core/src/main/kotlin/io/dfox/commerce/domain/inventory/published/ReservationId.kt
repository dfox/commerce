package io.dfox.commerce.domain.inventory.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/** A reservation is also the checkout that holds it, so this is the checkout's ID too. */
@JvmInline
value class ReservationId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<ReservationId>(::ReservationId)
}
