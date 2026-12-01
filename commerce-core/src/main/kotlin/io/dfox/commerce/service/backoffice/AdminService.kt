package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import kotlinx.coroutines.flow.Flow
import com.github.michaelbull.result.*
import io.dfox.commerce.domain.catalog.attribute.*
import io.dfox.commerce.domain.catalog.family.*
import io.dfox.commerce.domain.catalog.product.*
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.sales.order.Order
import io.dfox.commerce.domain.sales.order.OrderCursor
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.service.*
import io.dfox.commerce.service.backoffice.AdminServiceError.*
import io.dfox.commerce.service.reporting.ProductSalesCursor
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.service.reporting.SalesSummary
import io.dfox.commerce.service.catalog.search.ProductCursor
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.ProductSearch
import io.dfox.commerce.service.catalog.search.SortLanguage
import java.math.BigDecimal
import kotlin.time.Instant
import io.dfox.commerce.domain.inventory.InsufficientStock as RepositoryInsufficientStock

/**
 * What the admin page does, across every context: it edits the catalog and the stock, and reads
 * the orders, the sales, the product search and how far events have got between contexts. There's
 * no authentication on it yet.
 *
 * @param productRepository the catalog's products
 * @param productFamilyRepository the catalog's families, which a product's new values are checked
 * against
 * @param attributeRepository the catalog's attributes
 * @param productSearch the read model products are listed from
 * @param inventory each product's stock
 * @param orderRepository where orders are saved
 * @param productSales the sales report
 * @param subscriptions how far the subscriptions between contexts have got
 * @param photoStore where photos' files are kept, which a photo is checked against before it's
 * added
 * @param serviceLog where errors and events are reported
 * @param clock the time, which tests set
 */
class AdminService(
    private val productRepository: ProductRepository,
    private val productFamilyRepository: ProductFamilyRepository,
    private val attributeRepository: AttributeRepository,
    private val productSearch: ProductSearch,
    private val inventory: Inventory,
    private val orderRepository: OrderRepository,
    private val productSales: ProductSalesReport,
    private val subscriptions: SubscriptionMonitor,
    private val photoStore: PhotoStore,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Finds a page of the products, each with its stock. The search can be a moment behind the
     * catalog, so a product just created can take a moment to be listed.
     *
     * @param language the language whose names the list is in order of
     * @param query what the admin typed, which matches every product if it's blank
     * @param after the place to start after, or null to start with the first
     * @return a page of products as an admin sees them, with where the next page starts
     */
    suspend fun findProducts(
        language: SortLanguage,
        query: ProductQuery = ProductQuery.EVERY,
        after: ProductCursor? = null
    ): Page<AdminProductView, ProductCursor> {
        val products = productSearch.findPage(
            productRepository,
            query,
            filter = ProductFilter.NONE,
            language,
            after
        )
        val stock = inventory.findStock(products.items.map { it.id }.toSet(), clock())
        val attributes = findAttributesOf(products.items)
        return products.map { product -> AdminProductView(product, stock.getValue(product.id), attributes) }
    }

    /**
     * Finds one product with its stock, wherever it falls in the pages.
     *
     * @param id the product's ID
     * @return the product as an admin sees it, or [ProductNotFound] inside
     * [AdminServiceError.ProductRefused]
     */
    suspend fun findProduct(id: ProductId): Result<AdminProductView, AdminServiceError> =
        loadProduct(id)
            .map { product -> withStock(product) }
            .publishError()

    /**
     * A page of the versions the product has had, newest first, each with what changed from the
     * one before, starting before [before] or from the latest. A page reads only its own events,
     * and the kept version before its oldest, so an old page costs no more than a new one.
     *
     * @param id the product's ID
     * @param before the place to start before, or null to start with the latest
     * @param size the most versions the page holds
     * @return a page of versions, with where the next page starts, or [ProductNotFound] inside
     * [AdminServiceError.ProductRefused]
     */
    suspend fun findProductHistory(
        id: ProductId,
        before: ProductHistoryCursor? = null,
        size: Int = Page.SIZE
    ): Result<Page<ProductVersionView, ProductHistoryCursor>, AdminServiceError> =
        loadProduct(id)
            .map { product -> historyOf(product, before, size) }
            .publishError()

    /**
     * Finds a page of what each product has sold, best seller first, as the read model has it,
     * which can lag the latest orders.
     *
     * @param after the place to start after, or null to start with the best seller
     * @return a page of products' sales, with where the next page starts
     */
    suspend fun findSales(after: ProductSalesCursor? = null): Page<ProductSalesView, ProductSalesCursor> {
        val sales = productSales.findPage(after, Page.SIZE)
        val products = productRepository.findByIds(sales.items.map { it.productId }.toSet())
        // Products are never deleted, so every product that has sold can be found
        return sales.map { sold ->
            val product = products[sold.productId]
                ?: throw IllegalStateException("Product ${sold.productId} has sold, although products are never deleted")
            ProductSalesView(product, sold.unitsSold, sold.revenue)
        }
    }

    /**
     * Finds how many orders the sales have counted, and the money made from them, which can lag as
     * the sales do.
     *
     * @return the summary
     */
    suspend fun findSalesSummary(): SalesSummary = productSales.findSummary()

    /**
     * Follows the money made so far, less refunds. It lags the orders as the sales do.
     *
     * @return the total, and then each new total
     */
    fun followRevenue(): Flow<Money> = productSales.followRevenue()

    /**
     * Builds the sales again from every order event, which gives the same result as keeping them
     * up to date did, because a read model holds nothing that the events don't. It's reported as
     * [SalesRebuilt].
     *
     * @return the sales once they're built again
     */
    suspend fun rebuildSales(): SalesSummary {
        val summary = productSales.rebuild()
        serviceLog.recordEvent(SalesRebuilt(clock(), summary.orders))
        return summary
    }

    /**
     * Writes every product into the search again from the products topic. It's how a search that
     * has fallen out of step is put right, since it holds nothing that the topic doesn't. It's
     * reported as [SearchRebuilt].
     *
     * @return how many products were written
     */
    suspend fun rebuildSearch(): Int {
        val products = productSearch.rebuild()
        serviceLog.recordEvent(SearchRebuilt(clock(), products))
        return products
    }

    /**
     * Finds how far events have got between contexts, which shows where any are stuck.
     *
     * @return each subscription's progress
     */
    suspend fun findMessaging(): MessagingStatus = subscriptions.findStatus()

    /**
     * Finds a page of the orders, newest first.
     *
     * @param after the place to start after, or null to start with the newest
     * @return a page of orders, with where the next page starts
     */
    suspend fun findOrders(after: OrderCursor? = null): Page<Order, OrderCursor> = orderRepository.findPage(after, Page.SIZE)

    /**
     * Finds a page of the attributes, oldest first.
     *
     * @param after the place to start after, or null to start with the oldest
     * @return a page of attributes, with where the next page starts
     */
    suspend fun findAttributes(after: AttributeCursor? = null): Page<Attribute, AttributeCursor> =
        attributeRepository.findPage(after, Page.SIZE)

    /**
     * Makes a new attribute.
     *
     * @param names its name for each language tag
     * @return the attribute, or an [AdminServiceError] saying why it can't be made, such as
     * [AdminServiceError.InvalidAttribute]
     */
    suspend fun createAttribute(names: Map<String, String>): Result<Attribute, AdminServiceError> =
        Attribute.create(AttributeId.random(), names, createdAt = clock())
            .mapError(::InvalidAttribute)
            .andThen { event ->
                attributeRepository.save(event)
                    .map { Attribute.applyCreate(event) }
                    .mapError(::AttributeRefused)
            }
            .publishError()

    /**
     * Gives an attribute new names, in every language at once.
     *
     * @param id the attribute's ID
     * @param version the version that the caller read, so that a stale change can't undo a newer one
     * @param names its name for each language tag
     * @return the attribute after the change, or an [AdminServiceError] saying why it can't
     */
    suspend fun renameAttribute(
        id: AttributeId,
        version: Int,
        names: Map<String, String>
    ): Result<Attribute, AdminServiceError> =
        attributeRepository.findById(id)
            .toResultOr { AttributeRefused(AttributeNotFound(id)) }
            .toErrorIf({ attribute -> attribute.version != version }) { attribute ->
                AttributeRefused(AttributeVersionConflict(id, attribute.version, version + 1))
            }
            .andThen { attribute ->
                attribute.rename(names, clock())
                    .mapError(::InvalidAttribute)
                    .andThen { event -> if (event == null) Ok(attribute) else saveRename(attribute, event) }
            }
            .publishError()

    /** Saves the change to [attribute], unless something else changed it since it was read */
    private suspend fun saveRename(attribute: Attribute, event: AttributeRenamed): Result<Attribute, AdminServiceError> =
        attributeRepository.save(event)
            .mapError(::AttributeRefused)
            .map { attribute.applyEvent(event) }

    /**
     * Makes a new product, sold on its own, with no stock.
     *
     * @param sku its SKU, which no other product may have
     * @param texts its name and description for each language tag
     * @param attributes its values for each attribute
     * @param price what it costs, in dollars
     * @return the product as an admin sees it, or an [AdminServiceError] saying why it can't be
     * made, such as [AdminServiceError.InvalidProduct] listing every problem
     */
    suspend fun createProduct(
        sku: String,
        texts: Map<String, ProductTextInput>,
        attributes: Map<AttributeId, List<String>>,
        price: BigDecimal
    ): Result<AdminProductView, AdminServiceError> =
        Product.create(
            // The catalog keeps products with the same SKU together. One that isn't a SKU is refused, whatever its ID.
            id = Sku.of(sku).mapBoth(success = productRepository::newId, failure = { ProductId.random() }),
            sku,
            texts,
            attributes,
            price,
            createdAt = clock()
        )
            .mapError { errors -> InvalidProduct(errors) }
            .andThen { event -> checkAttributesExist(event.attributes).map { event } }
            .andThen { event ->
                productRepository.save(event)
                    .map { withStock(Product.applyCreate(event)) }
                    .mapError(::ProductRefused)
            }
            .publishError()

    /**
     * Changes a product's text, attributes and price together, as the admin's form saves them. A
     * product in a family gives the family its new values first, which refuses another product's.
     *
     * @param id the product's ID
     * @param version the version that the caller read, so that a stale change can't undo a newer one
     * @param texts its name and description for each language tag
     * @param attributes its values for each attribute
     * @param price what it costs, in dollars
     * @return the product as an admin sees it after the change, or an [AdminServiceError] saying why it can't
     */
    suspend fun updateProduct(
        id: ProductId,
        version: Int,
        texts: Map<String, ProductTextInput>,
        attributes: Map<AttributeId, List<String>>,
        price: BigDecimal
    ): Result<AdminProductView, AdminServiceError> =
        tryToUpdateProduct(
            id,
            version,
            texts,
            attributes,
            price
        ).publishError()

    /** Updates the product, if it's still at [version], and its family's values first */
    private suspend fun tryToUpdateProduct(
        id: ProductId,
        version: Int,
        texts: Map<String, ProductTextInput>,
        attributes: Map<AttributeId, List<String>>,
        price: BigDecimal
    ): Result<AdminProductView, AdminServiceError> =
        // Checked first, so that fixing a stale form's mistakes doesn't then find it out of date
        loadProductAt(id, version)
            .andThen { product ->
                product.update(
                    texts,
                    attributes,
                    price,
                    updatedAt = clock()
                )
                    .mapError(::InvalidProduct)
                    .andThen { event -> if (event == null) Ok(withStock(product)) else saveUpdate(product, event) }
            }

    /** Saves the change to [product], unless something else changed it since it was read */
    private suspend fun saveUpdate(product: Product, event: ProductUpdated): Result<AdminProductView, AdminServiceError> =
        checkAttributesExist(event.attributes)
            .andThen { changeFamilysValues(product, event) }
            .andThen { productRepository.save(event).mapError(::ProductRefused) }
            .map { withStock(product.applyEvent(event)) }

    /**
     * Gives the product's family the values that [event] has for what its products differ by, if
     * it's in one, which refuses another's. It's saved before the product, so if this stops in
     * between, the family has the new values and the product the old, until it's saved again.
     */
    private suspend fun changeFamilysValues(product: Product, event: ProductUpdated): Result<Unit, AdminServiceError> {
        val family = product.familyId?.let { productFamilyRepository.findById(it) }?.takeIf { it.has(product) } ?: return Ok(Unit)
        return VariantValues.of(event.attributes, family.attributes.toSet())
            .mapError { missing -> VariantValuesMissing(family.id, product.id, missing) }
            .andThen { values -> family.changeValues(product.id, values, clock()) }
            .andThen { changed -> if (changed == null) Ok(Unit) else productFamilyRepository.save(changed) }
            .mapError(::FamilyRefused)
    }

    /**
     * Shows a photo after the product's other photos.
     *
     * @param id the product's ID
     * @param version the version that the caller read, as for [updateProduct]
     * @param photoId the photo, which must have been uploaded
     * @return the product as an admin sees it after the change, or an [AdminServiceError] saying why it can't
     */
    suspend fun addPhoto(id: ProductId, version: Int, photoId: PhotoId): Result<AdminProductView, AdminServiceError> =
        checkPhotoExists(photoId)
            .andThen { changePhotos(id, version) { product -> product.addPhoto(photoId, clock()) } }
            .publishError()

    /**
     * Stops showing a photo with the product. Its file is kept.
     *
     * @param id the product's ID
     * @param version the version that the caller read
     * @param photoId the photo
     * @return the product as an admin sees it after the change, or an [AdminServiceError] saying why it can't
     */
    suspend fun removePhoto(id: ProductId, version: Int, photoId: PhotoId): Result<AdminProductView, AdminServiceError> =
        changePhotos(id, version) { product -> product.removePhoto(photoId, clock()) }.publishError()

    /**
     * Puts the product's photos in a new order.
     *
     * @param id the product's ID
     * @param version the version that the caller read
     * @param order the photos in their new order
     * @return the product as an admin sees it after the change, or an [AdminServiceError] saying why it can't
     */
    suspend fun reorderPhotos(id: ProductId, version: Int, order: List<PhotoId>): Result<AdminProductView, AdminServiceError> =
        changePhotos(id, version) { product -> product.reorderPhotos(order, clock()) }.publishError()

    /** Saves the event that [change] decides on for the product at [version], if it decides on one */
    private suspend fun changePhotos(
        id: ProductId,
        version: Int,
        change: (Product) -> Result<ProductEvent?, ProductError>
    ): Result<AdminProductView, AdminServiceError> =
        loadProductAt(id, version).andThen { product ->
            change(product)
                .mapError(::ProductRefused)
                .andThen { event ->
                    if (event == null) {
                        Ok(withStock(product))
                    }
                    else {
                        productRepository.save(event).mapError(::ProductRefused).map { withStock(product.applyEvent(event)) }
                    }
                }
        }

    /** That [photoId] was uploaded. Photos are never removed, so one that exists now still will when it's saved. */
    private suspend fun checkPhotoExists(photoId: PhotoId): Result<Unit, AdminServiceError> =
        if (photoStore.contains(photoId)) Ok(Unit) else Err(PhotosNotFound(setOf(photoId)))

    /**
     * Adds stock that arrived, such as a delivery. An admin changes stock by an amount and never
     * sets a total, so a change can't erase sales made since the form was read.
     *
     * @param id the product's ID
     * @param quantity how many arrived
     * @return the product as an admin sees it after the change, or an [AdminServiceError] saying why it can't
     */
    suspend fun receiveStock(id: ProductId, quantity: Int): Result<AdminProductView, AdminServiceError> =
        changeStock(id) { inventory.receive(id, quantity, clock()) }

    /**
     * Removes stock that left without being sold, such as after a count. Only stock that isn't
     * held can be removed.
     *
     * @param id the product's ID
     * @param quantity how many left
     * @return the product as an admin sees it after the change, or an [AdminServiceError] saying why it can't, such as [AdminServiceError.InsufficientStock]
     */
    suspend fun removeStock(id: ProductId, quantity: Int): Result<AdminProductView, AdminServiceError> =
        changeStock(id) { inventory.remove(id, quantity, clock()) }

    /** Makes the change to the product's stock, and reports any error */
    private suspend fun changeStock(
        id: ProductId,
        change: suspend () -> Result<Unit, InventoryError>
    ): Result<AdminProductView, AdminServiceError> =
        tryToChangeStock(id, change).publishError()

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, AdminServiceError>.publishError(): Result<T, AdminServiceError> =
        onErr { error -> serviceLog.recordError(error) }

    /** Makes the change to the product's stock, if the product exists */
    private suspend fun tryToChangeStock(
        id: ProductId,
        change: suspend () -> Result<Unit, InventoryError>
    ): Result<AdminProductView, AdminServiceError> =
        // Inventory accepts any ID, because it knows nothing about products
        loadProduct(id).andThen { product ->
            change()
                .mapError { error -> stockRefused(product, error) }
                .map { withStock(product) }
        }

    /**
     * Up to [size] of [product]'s versions before [before], or from its latest, newest first, each
     * with what's different from the one before it
     */
    private suspend fun historyOf(
        product: Product,
        before: ProductHistoryCursor?,
        size: Int
    ): Page<ProductVersionView, ProductHistoryCursor> {
        val newest = minOf(before?.version?.minus(1) ?: product.version, product.version)
        if (newest < 0) {
            return Page(emptyList(), null)
        }
        val oldest = (newest - size + 1).coerceAtLeast(0)
        val events = productRepository.findEvents(product.id, oldest, newest)
        val earlier = earlier(product.id, oldest)
        // The page's first event is the product's creation, or an edit of the version kept before it
        val versions = if (earlier == null) Product.versions(events) else events.runningFold(earlier, Product::applyEvent).drop(1)
        val views = versions.mapIndexed { index, version ->
            ProductVersionView(
                version,
                changedAt = events[index].createdAt,
                changes = (versions.getOrNull(index - 1) ?: earlier)?.let { version.changesSince(it) }.orEmpty()
            )
        }
        return Page(views.reversed(), if (oldest > 0) ProductHistoryCursor(oldest) else null)
    }

    /** The version before [version], or null if [version] is the product's first */
    private suspend fun earlier(id: ProductId, version: Int): Product? =
        if (version == 0) {
            null
        }
        else {
            productRepository.findVersion(id, version - 1)
                ?: throw IllegalStateException("Product $id has no version ${version - 1}, though it has later ones")
        }

    /** The product with [id] */
    private suspend fun loadProduct(id: ProductId): Result<Product, AdminServiceError> =
        productRepository.findById(id).toResultOr { ProductRefused(ProductNotFound(id)) }

    /**
     * The product, if it's still at [version], which a change was made from. Otherwise the
     * conflict that saving the change would find.
     */
    private suspend fun loadProductAt(id: ProductId, version: Int): Result<Product, AdminServiceError> =
        loadProduct(id).toErrorIf({ product -> product.version != version }) { product ->
            ProductRefused(ProductVersionConflict(id, product.version, version + 1))
        }

    /** The product with its stock and attributes */
    private suspend fun withStock(product: Product): AdminProductView {
        val stock = inventory.findStock(setOf(product.id), clock())
        return AdminProductView(product, stock.getValue(product.id), findAttributesOf(listOf(product)))
    }

    /**
     * That each attribute [attributes] has values for exists. Attributes are never deleted, so one
     * that exists now still will when the product is saved.
     */
    private suspend fun checkAttributesExist(attributes: ProductAttributes): Result<Unit, AdminServiceError> {
        val missing = attributes.ids - attributeRepository.findByIds(attributes.ids).keys
        return if (missing.isEmpty()) Ok(Unit) else Err(AttributesNotFound(missing))
    }

    /** Every attribute that [products] have values for */
    private suspend fun findAttributesOf(products: List<Product>): Map<AttributeId, Attribute> =
        attributeRepository.findByIds(products.flatMap { it.attributes.ids }.toSet())

    /** A shortage names the product, so that the message can say which it is */
    private fun stockRefused(product: Product, error: InventoryError): AdminServiceError =
        when (error) {
            is RepositoryInsufficientStock -> InsufficientStock(
                error.shortages.map { shortage ->
                    ProductShortage(
                        productId = shortage.productId,
                        translations = product.translations,
                        requested = shortage.requested,
                        available = shortage.available
                    )
                }
            )
            else -> InventoryRefused(error)
        }

}
