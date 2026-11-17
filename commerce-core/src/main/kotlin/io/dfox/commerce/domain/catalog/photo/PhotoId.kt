package io.dfox.commerce.domain.catalog.photo

import io.dfox.commerce.domain.IdFactory
import kotlin.uuid.Uuid

@JvmInline
value class PhotoId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object : IdFactory<PhotoId>(::PhotoId)
}
