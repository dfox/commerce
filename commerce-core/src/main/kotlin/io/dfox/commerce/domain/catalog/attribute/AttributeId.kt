package io.dfox.commerce.domain.catalog.attribute

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class AttributeId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<AttributeId>(::AttributeId)
}
