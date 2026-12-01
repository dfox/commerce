package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import com.github.michaelbull.result.Result

/**
 * Each restock that has finished. Finishing one is what inventory tells the other contexts, so
 * recording it is publishing it.
 */
interface RestockRepository {
    /**
     * Finds a finished restock.
     *
     * @param restockId the restock
     * @return the restock, or null if it hasn't finished
     */
    suspend fun findRestock(restockId: RestockId): StockRestocked?

    /**
     * Records that a restock has finished, which publishes it.
     *
     * @param restocked the finished restock
     * @return nothing if it's recorded, or [StockAlreadyReturned] if it was recorded already
     */
    suspend fun save(restocked: StockRestocked): Result<Unit, RestockRepositoryError>
}
