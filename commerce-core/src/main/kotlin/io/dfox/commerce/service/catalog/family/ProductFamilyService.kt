package io.dfox.commerce.service.catalog.family

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.get
import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapBoth
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.onErr
import com.github.michaelbull.result.orElse
import com.github.michaelbull.result.toErrorIf
import com.github.michaelbull.result.toResultOr
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductCreated
import io.dfox.commerce.domain.catalog.product.ProductInAnotherFamily
import io.dfox.commerce.domain.catalog.product.ProductJoinedFamily
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.AttributesNotFound
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.FamilyRefused
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.InvalidProduct
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.InvalidValues
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.ProductRefused
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.SkuNotFound
import io.dfox.commerce.service.findEvery
import io.dfox.commerce.service.now
import kotlin.time.Instant

/**
 * Products shown together as versions of one thing. Putting a product in a family changes both, as
 * two saves, the family's first, since it's the one that can refuse the product's values.
 *
 * @param familyRepository where families are saved
 * @param productRepository the catalog's products, which join families
 * @param attributeRepository the catalog's attributes, which a family's products differ by
 * @param serviceLog where errors are reported
 * @param clock the time, which tests set
 */
class ProductFamilyService(
    private val familyRepository: ProductFamilyRepository,
    private val productRepository: ProductRepository,
    private val attributeRepository: AttributeRepository,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Finds a family as an admin sees it.
     *
     * @param id the family's ID
     * @return the family, or [ProductFamilyNotFound] inside [ProductFamilyServiceError.FamilyRefused]
     */
    suspend fun find(id: ProductFamilyId): Result<ProductFamilyView, ProductFamilyServiceError> =
        loadFamily(id)
            .map { family -> viewOf(family) }
            .publishError()

    /**
     * Makes a new family, with no products yet.
     *
     * @param texts its text for each language tag
     * @param attributes what its products will differ by, in the order a shopper chooses them
     * @return the family as it is now, or a [ProductFamilyServiceError] saying why it can't
     */
    suspend fun create(
        texts: Map<String, ProductTextInput>,
        attributes: List<AttributeId>
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        createFamily(texts, attributes)
            .map { family -> viewOf(family) }
            .publishError()

    /**
     * Makes a family from [productId], with its text, and puts it in as the first product, with
     * [values] for the attributes the family's products will differ by, in that order. If it stops
     * after the family is made, the family is left with no products, which nobody sees.
     *
     * @param productId the product
     * @param values its value for each attribute the family's products will differ by, in order
     * @return the family as it is now, or a [ProductFamilyServiceError] saying why it can't
     */
    suspend fun createFrom(
        productId: ProductId,
        values: Map<AttributeId, String>
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        parse(values)
            .andThen { valid ->
                loadProduct(productId)
                    .andThen { product -> checkInNoFamily(product) }
                    .andThen { product ->
                        createFamily(product.translations.toInput(), values.keys.toList())
                            .andThen { family -> add(family, product, valid) }
                    }
            }
            .map { family -> viewOf(family) }
            .publishError()

    /**
     * Puts a product in a family. If it stops after the family's save, the family lists a product
     * that hasn't joined it, and adding it again finishes the job.
     *
     * @param id the family's ID
     * @param version the family's version that the caller read
     * @param productId the product
     * @param values its value for each attribute the family's products differ by
     * @return the family as it is now, or a [ProductFamilyServiceError] saying why it can't
     */
    suspend fun addProduct(
        id: ProductFamilyId,
        version: Int,
        productId: ProductId,
        values: Map<AttributeId, String>
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        addTo(id, version, values) { loadProduct(productId) }

    /**
     * Puts a product in a family by its SKU, as [addProduct] does.
     *
     * @param id the family's ID
     * @param version the family's version that the caller read
     * @param sku the product's SKU
     * @param values its value for each attribute the family's products differ by
     * @return the family as it is now, or a [ProductFamilyServiceError] saying why it can't
     */
    suspend fun addProductWithSku(
        id: ProductFamilyId,
        version: Int,
        sku: String,
        values: Map<AttributeId, String>
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        addTo(id, version, values) {
            Sku.of(sku).get()?.let { valid -> productRepository.findBySku(valid) }.toResultOr { SkuNotFound(sku) }
        }

    /**
     * Makes a new product and puts it in the family. The family is asked first, so that values it
     * refuses don't leave a product behind. If it stops after the product is saved, the product is
     * sold on its own, and [addProductWithSku] finishes the job.
     *
     * @param id the family's ID
     * @param version the family's version that the caller read
     * @param variant the new product, with its values
     * @return the family as it is now, or a [ProductFamilyServiceError] saying why it can't
     */
    suspend fun addNewProduct(
        id: ProductFamilyId,
        version: Int,
        variant: NewVariant
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        parse(variant.values)
            .andThen { values ->
                loadFamilyAt(id, version).andThen { family ->
                    createEvent(variant)
                        .andThen { event ->
                            family.addProduct(event.productId, values, clock())
                                .mapError(::FamilyRefused)
                                .andThen { checkAttributesExist(event.attributes.ids) }
                                .andThen { productRepository.save(event).mapError(::ProductRefused) }
                                .andThen { add(family, Product.applyCreate(event), values) }
                        }
                }
            }
            .map { family -> viewOf(family) }
            .publishError()

    /**
     * Changes a family's text, in every language at once.
     *
     * @param id the family's ID
     * @param version the version that the caller read, so that a stale change can't undo a newer one
     * @param texts its text for each language tag
     * @return the family as it is now, or a [ProductFamilyServiceError] saying why it can't
     */
    suspend fun updateText(
        id: ProductFamilyId,
        version: Int,
        texts: Map<String, ProductTextInput>
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        loadFamilyAt(id, version)
            .andThen { family ->
                family.updateText(texts, clock())
                    .mapError(::FamilyRefused)
                    .andThen { event -> if (event == null) Ok(family) else save(family, event) }
            }
            .map { family -> viewOf(family) }
            .publishError()

    /**
     * Changes what a family's products differ by. A product's value for an attribute they didn't
     * differ by before is its own for that attribute.
     *
     * @param id the family's ID
     * @param version the version that the caller read
     * @param attributes what the products will differ by, in the order a shopper chooses them
     * @return the family as it is now, or a [ProductFamilyServiceError] saying why it can't
     */
    suspend fun changeAttributes(
        id: ProductFamilyId,
        version: Int,
        attributes: List<AttributeId>
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        loadFamilyAt(id, version)
            .andThen { family ->
                val products = productRepository.findByIds(family.products.map { it.productId }.toSet())
                checkAttributesExist(attributes.toSet())
                    .andThen {
                        family.changeAttributes(attributes, products.mapValues { (_, product) -> product.attributes }, clock())
                            .mapError(::FamilyRefused)
                    }
                    .andThen { event -> if (event == null) Ok(family) else save(family, event) }
            }
            .map { family -> viewOf(family) }
            .publishError()

    /** Puts the product that [product] finds in the family, if it's still at [version] */
    private suspend fun addTo(
        id: ProductFamilyId,
        version: Int,
        values: Map<AttributeId, String>,
        product: suspend () -> Result<Product, ProductFamilyServiceError>
    ): Result<ProductFamilyView, ProductFamilyServiceError> =
        parse(values)
            .andThen { valid ->
                loadFamilyAt(id, version).andThen { family ->
                    product().andThen { found -> add(family, found, valid) }
                }
            }
            .map { family -> viewOf(family) }
            .publishError()

    /** The values, checked */
    private fun parse(values: Map<AttributeId, String>): Result<VariantValues, ProductFamilyServiceError> =
        VariantValues.parse(values).mapError(::InvalidValues)

    /** Makes and saves a new family, once its attributes are known to exist */
    private suspend fun createFamily(
        texts: Map<String, ProductTextInput>,
        attributes: List<AttributeId>
    ): Result<ProductFamily, ProductFamilyServiceError> =
        ProductFamily.create(ProductFamilyId.random(), texts, attributes, clock())
            .mapError(::FamilyRefused)
            .andThen { event -> checkAttributesExist(event.attributes.toSet()).map { event } }
            .andThen { event ->
                familyRepository.save(event).mapError(::FamilyRefused).map { ProductFamily.applyCreate(event) }
            }

    /** The new product's creation, with the values that set it apart among its attributes */
    private fun createEvent(variant: NewVariant): Result<ProductCreated, ProductFamilyServiceError> =
        Product.create(
            // The catalog keeps products with the same SKU together. One that isn't a SKU is refused, whatever its ID.
            id = Sku.of(variant.sku).mapBoth(success = productRepository::newId, failure = { ProductId.random() }),
            variant.sku,
            variant.texts,
            attributes = variant.attributes + variant.values.mapValues { (_, value) -> listOf(value) },
            variant.price,
            createdAt = clock()
        ).mapError(::InvalidProduct)

    /** The product, if it's in no family yet */
    private fun checkInNoFamily(product: Product): Result<Product, ProductFamilyServiceError> =
        product.familyId?.let { familyId -> Err(ProductRefused(ProductInAnotherFamily(product.id, familyId))) } ?: Ok(product)

    /** The family with each product it lists. Products and attributes are never deleted, so it has each of them. */
    private suspend fun viewOf(family: ProductFamily): ProductFamilyView {
        val products = productRepository.findEvery(family.products.map { it.productId }.toSet()).getOrThrow { missing ->
            IllegalStateException("Family ${family.id} lists products that don't exist: $missing")
        }
        return ProductFamilyView(
            family,
            products = family.products.map { products.getValue(it.productId) },
            attributes = attributeRepository.findByIds(family.attributes.toSet())
        )
    }

    /** Lists the product in the family, then saves that it joined, or stops listing one that can't */
    private suspend fun add(
        family: ProductFamily,
        product: Product,
        values: VariantValues
    ): Result<ProductFamily, ProductFamilyServiceError> =
        product.joinFamily(family.id, values, clock())
            .mapError(::ProductRefused)
            .orElse { refused -> stopListing(family, product.id).andThen { Err(refused) } }
            .andThen { joined -> list(family, product.id, values).andThen { listed -> join(joined).map { listed } } }

    /** The family listing [productId], saved unless it did already */
    private suspend fun list(
        family: ProductFamily,
        productId: ProductId,
        values: VariantValues
    ): Result<ProductFamily, ProductFamilyServiceError> =
        family.addProduct(productId, values, clock())
            .mapError(::FamilyRefused)
            .andThen { event -> if (event == null) Ok(family) else save(family, event) }

    /** Saves that the product joined, unless it had already */
    private suspend fun join(joined: ProductJoinedFamily?): Result<Unit, ProductFamilyServiceError> =
        if (joined == null) Ok(Unit) else productRepository.save(joined).mapError(::ProductRefused)

    /**
     * Stops listing a product that can't join the family, which the family lists only if it joined
     * another one between this family's save and its own
     */
    private suspend fun stopListing(family: ProductFamily, productId: ProductId): Result<ProductFamily, ProductFamilyServiceError> =
        if (family.valuesOf(productId) == null) {
            Ok(family)
        }
        else {
            family.removeProduct(productId, clock())
                .mapError(::FamilyRefused)
                .andThen { event -> save(family, event) }
        }

    /** Saves the family's event, and gives the family after it */
    private suspend fun save(family: ProductFamily, event: ProductFamilyEvent): Result<ProductFamily, ProductFamilyServiceError> =
        familyRepository.save(event).mapError(::FamilyRefused).map { family.applyEvent(event) }

    /** The family with [id] */
    private suspend fun loadFamily(id: ProductFamilyId): Result<ProductFamily, ProductFamilyServiceError> =
        familyRepository.findById(id).toResultOr { FamilyRefused(ProductFamilyNotFound(id)) }

    /** The family, as long as it's still at [version] */
    private suspend fun loadFamilyAt(id: ProductFamilyId, version: Int): Result<ProductFamily, ProductFamilyServiceError> =
        loadFamily(id)
            .toErrorIf({ family -> family.version != version }) { family ->
                FamilyRefused(ProductFamilyVersionConflict(id, family.version, version + 1))
            }

    /** The product with [id] */
    private suspend fun loadProduct(id: ProductId): Result<Product, ProductFamilyServiceError> =
        productRepository.findById(id).toResultOr { ProductRefused(ProductNotFound(id)) }

    /** That every attribute exists. Attributes are never deleted, so one that exists now still will when it's saved. */
    private suspend fun checkAttributesExist(ids: Set<AttributeId>): Result<Unit, ProductFamilyServiceError> {
        val missing = ids - attributeRepository.findByIds(ids).keys
        return if (missing.isEmpty()) Ok(Unit) else Err(AttributesNotFound(missing))
    }

    /** Reports the error, if there is one, to the service log */
    private suspend fun <T> Result<T, ProductFamilyServiceError>.publishError(): Result<T, ProductFamilyServiceError> =
        onErr { error -> serviceLog.recordError(error) }
}
