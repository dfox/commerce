package io.dfox.commerce.domain.catalog.published

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class ProductId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<ProductId>(::ProductId)
}
