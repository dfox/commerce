package io.dfox.commerce.domain.catalog.family

import com.github.michaelbull.result.Result

/** Where families are saved, as their events, and found again */
interface ProductFamilyRepository {
    /**
     * Finds a family as it is now.
     *
     * @param id the family's ID
     * @return the family, or null if there's no such family
     */
    suspend fun findById(id: ProductFamilyId): ProductFamily?

    /**
     * Finds several families at once.
     *
     * @param ids the families' IDs
     * @return the families that exist, by ID, leaving out any that doesn't
     */
    suspend fun findByIds(ids: Set<ProductFamilyId>): Map<ProductFamilyId, ProductFamily>

    /**
     * Saves an event, if the family is still at the version its command was handled on.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [ProductFamilyRepositoryError] saying why it wasn't
     */
    suspend fun save(event: ProductFamilyEvent): Result<Unit, ProductFamilyRepositoryError>
}
