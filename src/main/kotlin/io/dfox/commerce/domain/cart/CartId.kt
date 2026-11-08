package io.dfox.commerce.domain.cart

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.uuid
import kotlin.uuid.Uuid

@JvmInline
value class CartId(val value: Uuid) {
    override fun toString() = value.toString()

    companion object {
        fun random() = CartId(Uuid.random())

        fun of(string: String): Result<CartId, InvalidUuid> =
            uuid(string).map(::CartId)
    }
}
