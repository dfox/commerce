package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.Result

interface ShowcaseRepository {
    /**
     * An ID for a new showcase named [name]. The repository chooses it, so that it can keep
     * showcases with the same name together, which is how it tells whether a name is taken.
     */
    fun newId(name: ShowcaseName): ShowcaseId

    suspend fun findById(id: ShowcaseId): Showcase?

    /** The showcase named [name], or null if none is */
    suspend fun findByName(name: ShowcaseName): Showcase?

    suspend fun save(event: ShowcaseEvent): Result<Unit, ShowcaseRepositoryError>
}
