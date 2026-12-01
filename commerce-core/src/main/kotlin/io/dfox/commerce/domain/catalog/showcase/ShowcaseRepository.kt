package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.Result

/** Where showcases are saved, as their events, and found again */
interface ShowcaseRepository {
    /**
     * Chooses an ID for a new showcase. The repository chooses it, so that it can keep showcases
     * with the same name together, which is how it tells whether a name is taken.
     *
     * @param name the new showcase's name
     * @return the ID
     */
    fun newId(name: ShowcaseName): ShowcaseId

    /**
     * Finds a showcase as it is now.
     *
     * @param id the showcase's ID
     * @return the showcase, or null if there's no such showcase
     */
    suspend fun findById(id: ShowcaseId): Showcase?

    /**
     * Finds a showcase by its name.
     *
     * @param name the name
     * @return the showcase, or null if none has [name]
     */
    suspend fun findByName(name: ShowcaseName): Showcase?

    /**
     * Saves an event, if the showcase is still at the version its command was handled on.
     *
     * @param event the event to save
     * @return nothing if it's saved, or a [ShowcaseRepositoryError] saying why it wasn't
     */
    suspend fun save(event: ShowcaseEvent): Result<Unit, ShowcaseRepositoryError>
}
