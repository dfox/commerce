package io.dfox.commerce.domain.product

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.uuid
import kotlin.uuid.Uuid

@JvmInline
value class ProductId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object {
        fun random() = ProductId(Uuid.random())

        fun of(string: String): Result<ProductId, InvalidUuid> =
            uuid(string).map(::ProductId)
    }
}
