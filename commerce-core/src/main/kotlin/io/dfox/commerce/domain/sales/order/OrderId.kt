package io.dfox.commerce.domain.sales.order

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class OrderId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<OrderId>(::OrderId)
}
