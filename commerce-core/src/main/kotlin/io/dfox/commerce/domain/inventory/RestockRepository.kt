package io.dfox.commerce.domain.inventory

import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import com.github.michaelbull.result.Result

/**
 * Each restock that has finished. Finishing one is what inventory tells the other contexts, so
 * recording it is publishing it.
 */
interface RestockRepository {
    /** The finished restock, or null if it hasn't finished */
    suspend fun findRestock(restockId: RestockId): StockRestocked?

    /** Records [restocked], unless it's recorded already, which is refused with [StockAlreadyReturned] */
    suspend fun save(restocked: StockRestocked): Result<Unit, RestockRepositoryError>
}
