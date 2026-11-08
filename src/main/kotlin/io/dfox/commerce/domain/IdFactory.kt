package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.uuid
import kotlin.uuid.Uuid

/** The factories each ID class has, for its companion object to extend */
abstract class IdFactory<T>(private val create: (Uuid) -> T) {
    fun random(): T = create(Uuid.random())

    fun of(string: String): Result<T, InvalidUuid> =
        uuid(string).map(create)
}
