package io.dfox.commerce.domain.operations.deadletter

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class DeadLetterId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<DeadLetterId>(::DeadLetterId)
}
