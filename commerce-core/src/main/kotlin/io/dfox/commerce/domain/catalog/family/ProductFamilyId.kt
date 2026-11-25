package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class ProductFamilyId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<ProductFamilyId>(::ProductFamilyId)
}
