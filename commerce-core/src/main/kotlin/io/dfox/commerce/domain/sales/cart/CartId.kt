package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class CartId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<CartId>(::CartId)
}
