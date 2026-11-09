package io.dfox.commerce.domain.sales.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class ReturnId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<ReturnId>(::ReturnId)
}
