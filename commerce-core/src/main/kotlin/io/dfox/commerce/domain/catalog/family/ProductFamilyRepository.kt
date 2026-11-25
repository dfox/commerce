package io.dfox.commerce.domain.catalog.family

import com.github.michaelbull.result.Result

interface ProductFamilyRepository {
    suspend fun findById(id: ProductFamilyId): ProductFamily?

    suspend fun save(event: ProductFamilyEvent): Result<Unit, ProductFamilyRepositoryError>
}
