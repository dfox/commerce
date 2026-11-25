package io.dfox.commerce.service.catalog.family

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.map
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
import io.dfox.commerce.domain.catalog.product.ProductJoinedFamily
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.AttributesNotFound
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.FamilyRefused
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.InvalidValues
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.ProductRefused
import io.dfox.commerce.service.now
import kotlin.time.Instant

/**
 * Products shown together as versions of one thing. Putting a product in a family changes both, as
 * two saves, the family's first, since it's the one that can refuse the product's values.
 */
class ProductFamilyService(
    private val familyRepository: ProductFamilyRepository,
    private val productRepository: ProductRepository,
    private val attributeRepository: AttributeRepository,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /** A new family, with no products yet, which will differ by [attributes] */
    suspend fun create(
        texts: Map<String, ProductTextInput>,
        attributes: List<AttributeId>
    ): Result<ProductFamily, ProductFamilyServiceError> =
        ProductFamily.create(ProductFamilyId.random(), texts, attributes, clock())
            .mapError(::FamilyRefused)
            .andThen { event -> checkAttributesExist(event.attributes.toSet()).map { event } }
            .andThen { event ->
                familyRepository.save(event).mapError(::FamilyRefused).map { ProductFamily.applyCreate(event) }
            }
            .publishError()

    /**
     * Puts [productId] in the family, with [values] for the attributes its products differ by.
     * [version] is the family's that the caller read. If it stops after the family's save, the
     * family lists a product that hasn't joined it, and adding it again finishes the job.
     */
    suspend fun addProduct(
        id: ProductFamilyId,
        version: Int,
        productId: ProductId,
        values: Map<AttributeId, String>
    ): Result<ProductFamily, ProductFamilyServiceError> =
        VariantValues.parse(values)
            .mapError(::InvalidValues)
            .andThen { valid ->
                loadFamilyAt(id, version).andThen { family ->
                    loadProduct(productId).andThen { product -> add(family, product, valid) }
                }
            }
            .publishError()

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

    private suspend fun save(family: ProductFamily, event: ProductFamilyEvent): Result<ProductFamily, ProductFamilyServiceError> =
        familyRepository.save(event).mapError(::FamilyRefused).map { family.applyEvent(event) }

    /** The family, as long as it's still at [version] */
    private suspend fun loadFamilyAt(id: ProductFamilyId, version: Int): Result<ProductFamily, ProductFamilyServiceError> =
        familyRepository.findById(id)
            .toResultOr { FamilyRefused(ProductFamilyNotFound(id)) }
            .toErrorIf({ family -> family.version != version }) { family ->
                FamilyRefused(ProductFamilyVersionConflict(id, family.version, version + 1))
            }

    private suspend fun loadProduct(id: ProductId): Result<Product, ProductFamilyServiceError> =
        productRepository.findById(id).toResultOr { ProductRefused(ProductNotFound(id)) }

    /** That every attribute exists. Attributes are never deleted, so one that exists now still will when it's saved. */
    private suspend fun checkAttributesExist(ids: Set<AttributeId>): Result<Unit, ProductFamilyServiceError> {
        val missing = ids - attributeRepository.findByIds(ids).keys
        return if (missing.isEmpty()) Ok(Unit) else Err(AttributesNotFound(missing))
    }

    private suspend fun <T> Result<T, ProductFamilyServiceError>.publishError(): Result<T, ProductFamilyServiceError> =
        onErr { error -> serviceLog.recordError(error) }
}
