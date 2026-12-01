package io.dfox.commerce.service.catalog.showcase

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.toErrorIf
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseError
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseRepository
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError.ProductNotFound
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError.ShowcaseNotFound
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError.ShowcaseRefused
import io.dfox.commerce.service.findEvery
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.now
import io.dfox.commerce.service.sales.cart.ProductView
import kotlin.time.Instant

/**
 * The products the shop puts in front of shoppers, such as on its home page. Showcases are
 * created when the shop is seeded, so the admin only changes what one shows.
 *
 * @param showcaseRepository where showcases are saved
 * @param productRepository the catalog's products, which a showcase shows
 * @param inventory how many of each product are available
 * @param serviceLog where errors are reported
 * @param clock the time, which tests set
 */
class ShowcaseService(
    private val showcaseRepository: ShowcaseRepository,
    private val productRepository: ProductRepository,
    private val inventory: Inventory,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Finds a showcase, with each product as the shop shows it, in order.
     *
     * @param name the showcase's name
     * @return the showcase, or [ShowcaseServiceError.ShowcaseNotFound]
     */
    suspend fun findShowcase(name: ShowcaseName): Result<ShowcaseView, ShowcaseServiceError> =
        loadShowcase(name)
            .map { showcase -> viewOf(showcase) }
            .publishError()

    /**
     * Shows a product after the showcase's other products.
     *
     * @param name the showcase's name
     * @param version the version the caller read, so that a stale change can't undo a newer one
     * @param productId the product
     * @return the showcase after the change, or a [ShowcaseServiceError] saying why it can't
     */
    suspend fun addProduct(name: ShowcaseName, version: Int, productId: ProductId): Result<ShowcaseView, ShowcaseServiceError> =
        checkProductExists(productId)
            .andThen { change(name, version) { showcase -> showcase.addProduct(productId, clock()) } }
            .publishError()

    /**
     * Stops showing a product.
     *
     * @param name the showcase's name
     * @param version the version the caller read
     * @param productId the product
     * @return the showcase after the change, or a [ShowcaseServiceError] saying why it can't
     */
    suspend fun removeProduct(name: ShowcaseName, version: Int, productId: ProductId): Result<ShowcaseView, ShowcaseServiceError> =
        change(name, version) { showcase -> showcase.removeProduct(productId, clock()) }.publishError()

    /**
     * Puts the showcase's products in a new order.
     *
     * @param name the showcase's name
     * @param version the version the caller read
     * @param order the products in their new order
     * @return the showcase after the change, or a [ShowcaseServiceError] saying why it can't
     */
    suspend fun reorder(name: ShowcaseName, version: Int, order: List<ProductId>): Result<ShowcaseView, ShowcaseServiceError> =
        change(name, version) { showcase -> showcase.reorder(order, clock()) }.publishError()

    /** The showcase named [name] */
    private suspend fun loadShowcase(name: ShowcaseName): Result<Showcase, ShowcaseServiceError> =
        showcaseRepository.findByName(name).toResultOr { ShowcaseNotFound(name) }

    /** Saves the event that [change] decides on for the showcase at [version], if it decides on one */
    private suspend fun change(
        name: ShowcaseName,
        version: Int,
        change: (Showcase) -> Result<ShowcaseEvent?, ShowcaseError>
    ): Result<ShowcaseView, ShowcaseServiceError> =
        loadShowcaseAt(name, version).andThen { showcase ->
            change(showcase)
                .mapError(::ShowcaseRefused)
                .andThen { event ->
                    if (event == null) {
                        Ok(viewOf(showcase))
                    }
                    else {
                        showcaseRepository.save(event).mapError(::ShowcaseRefused).map { viewOf(showcase.applyEvent(event)) }
                    }
                }
        }

    /** The showcase, as long as it's still at [version] */
    private suspend fun loadShowcaseAt(name: ShowcaseName, version: Int): Result<Showcase, ShowcaseServiceError> =
        loadShowcase(name).toErrorIf({ showcase -> showcase.version != version }) { showcase ->
            ShowcaseRefused(ShowcaseVersionConflict(showcase.id, showcase.version, version + 1))
        }

    /** That [productId] exists. Products are never deleted, so one that exists now still will when it's saved. */
    private suspend fun checkProductExists(productId: ProductId): Result<Unit, ShowcaseServiceError> =
        if (productRepository.findById(productId) != null) Ok(Unit) else Err(ProductNotFound(productId))

    /** The showcase with its products, each with how many are available, in the showcase's order */
    private suspend fun viewOf(showcase: Showcase): ShowcaseView {
        // Products are never deleted and are checked before they're added, so every one is there
        val products = productRepository.findEvery(showcase.products.toSet()).getOrThrow { missing ->
            IllegalStateException("Showcase ${showcase.id} shows products that don't exist: $missing")
        }
        val availability = inventory.findAvailability(products.keys, clock())
        return ShowcaseView(
            showcase,
            products = showcase.products.map { id -> ProductView(products.getValue(id), availability.getValue(id)) }
        )
    }

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, ShowcaseServiceError>.publishError(): Result<T, ShowcaseServiceError> =
        onErr { error -> serviceLog.recordError(error) }
}
