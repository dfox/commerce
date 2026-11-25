package io.dfox.commerce.domain.catalog.family

import com.github.michaelbull.result.Result

interface ProductFamilyRepository {
    suspend fun findById(id: ProductFamilyId): ProductFamily?

    /** The families with [ids] that exist. One that doesn't is left out. */
    suspend fun findByIds(ids: Set<ProductFamilyId>): Map<ProductFamilyId, ProductFamily>

    suspend fun save(event: ProductFamilyEvent): Result<Unit, ProductFamilyRepositoryError>
}
