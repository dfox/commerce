package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import io.dfox.commerce.validation.InvalidUuid
import io.dfox.commerce.validation.uuid
import kotlin.uuid.Uuid

/**
 * The factories each ID class has, for its companion object to extend.
 *
 * @param create wraps a UUID as the ID
 */
abstract class IdFactory<T>(private val create: (Uuid) -> T) {
    /**
     * Makes a new ID.
     *
     * @return an ID from a random UUID
     */
    fun random(): T = create(Uuid.random())

    /**
     * Reads an ID, such as one in a URL.
     *
     * @param string the text to read
     * @return the ID, or [InvalidUuid] if [string] isn't a UUID
     */
    fun of(string: String): Result<T, InvalidUuid> =
        uuid(string).map(create)
}
