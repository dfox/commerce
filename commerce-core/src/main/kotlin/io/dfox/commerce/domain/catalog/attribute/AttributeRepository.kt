package io.dfox.commerce.domain.catalog.attribute

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page

/** Where attributes are saved, as their events, and found again */
interface AttributeRepository {
    /**
     * Finds an attribute as it is now.
     *
     * @param id the attribute's ID
     * @return the attribute, or null if there's no such attribute
     */
    suspend fun findById(id: AttributeId): Attribute?

    /**
     * Finds several attributes at once.
     *
     * @param ids the attributes' IDs
     * @return the attributes that exist, by ID, leaving out any that doesn't
     */
    suspend fun findByIds(ids: Set<AttributeId>): Map<AttributeId, Attribute>

    /**
     * Finds a page of the attributes, oldest first.
     *
     * @param after the place to start after, or null to start with the oldest
     * @param size the most attributes the page holds
     * @return a page of attributes, with where the next page starts
     */
    suspend fun findPage(after: AttributeCursor?, size: Int): Page<Attribute, AttributeCursor>

    /**
     * Saves an event, if the attribute is still at the version its command was handled on.
     *
     * @param event the event to save
     * @return nothing if it's saved, or an [AttributeRepositoryError] saying why it wasn't
     */
    suspend fun save(event: AttributeEvent): Result<Unit, AttributeRepositoryError>
}
