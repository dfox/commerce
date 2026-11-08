package io.dfox.commerce.domain.inventory

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.uuid
import kotlin.uuid.Uuid

/** A reservation is also the checkout that holds it, so this is the checkout's ID too. */
@JvmInline
value class ReservationId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object {
        fun random() = ReservationId(Uuid.random())

        fun of(string: String): Result<ReservationId, InvalidUuid> =
            uuid(string).map(::ReservationId)
    }
}
