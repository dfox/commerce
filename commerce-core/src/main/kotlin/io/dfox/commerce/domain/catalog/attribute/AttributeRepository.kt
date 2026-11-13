package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page

interface AttributeRepository {
    suspend fun findById(id: AttributeId): Attribute?

    /** The attributes with [ids] that exist. One that doesn't is left out. */
    suspend fun findByIds(ids: Set<AttributeId>): Map<AttributeId, Attribute>

    /** Up to [size] attributes, oldest first, starting after [after], or with the oldest if it's null */
    suspend fun findPage(after: AttributeCursor?, size: Int): Page<Attribute, AttributeCursor>

    suspend fun save(event: AttributeEvent): Result<Unit, AttributeRepositoryError>
}
