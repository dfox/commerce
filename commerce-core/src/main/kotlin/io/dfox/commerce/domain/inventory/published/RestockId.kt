package io.dfox.commerce.domain.inventory.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

/** Names stock taken back into inventory, so that the same stock can't be taken back twice */
@JvmInline
value class RestockId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<RestockId>(::RestockId)
}
