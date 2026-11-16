package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page

interface AttributeRepository {
    suspend fun findById(id: AttributeId): Attribute?

    /** The attributes with [ids] that exist. One that doesn't is left out. */
    suspend fun findByIds(ids: Set<AttributeId>): Map<AttributeId, Attribute>

    /** Up to [size] attributes, oldest first, starting after [after], or with the oldest if it's null */
    suspend fun findPage(after: AttributeCursor?, size: Int): Page<Attribute, AttributeCursor>

    /**
     * The attribute's saved events from [fromSequenceNumber] to [toSequenceNumber], in order, or to
     * its latest if that's earlier. Empty if there are none, which includes an attribute that
     * doesn't exist.
     */
    suspend fun findEvents(
        attributeId: AttributeId,
        fromSequenceNumber: Int,
        toSequenceNumber: Int = Int.MAX_VALUE
    ): List<AttributeEvent>

    /** The attribute as it was at [version]. Null if it doesn't exist or never had that version. */
    suspend fun findVersion(id: AttributeId, version: Int): Attribute?

    suspend fun save(event: AttributeEvent): Result<Unit, AttributeRepositoryError>
}
