package io.dfox.commerce.domain.catalog.showcase

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class ShowcaseId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<ShowcaseId>(::ShowcaseId)
}
