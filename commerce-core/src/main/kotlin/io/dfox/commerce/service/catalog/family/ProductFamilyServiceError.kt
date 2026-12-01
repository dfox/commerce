package io.dfox.commerce.service.catalog.family

import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamilyError
import io.dfox.commerce.domain.catalog.product.ProductError
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.validation.ValidationError

/** What the product family service can't do */
sealed interface ProductFamilyServiceError : ServiceError {
    /**
     * The family refused the change, or wasn't found, as the domain reports it.
     *
     * @property error why
     */
    data class FamilyRefused(val error: ProductFamilyError): ProductFamilyServiceError

    /**
     * The product refused to join the family, or wasn't found, as the domain reports it.
     *
     * @property error why
     */
    data class ProductRefused(val error: ProductError): ProductFamilyServiceError

    /**
     * The values a product was given for the family's attributes aren't valid.
     *
     * @property errors every problem with them
     */
    data class InvalidValues(val errors: List<ValidationError>): ProductFamilyServiceError

    /**
     * A new variant isn't a valid product.
     *
     * @property errors every problem with it, each under its field
     */
    data class InvalidProduct(val errors: List<ValidationError>): ProductFamilyServiceError

    /**
     * No product has the SKU, which the domain, adding products by ID, can't say.
     *
     * @property sku the SKU
     */
    data class SkuNotFound(val sku: String): ProductFamilyServiceError

    /**
     * A family was given attributes that don't exist, which the family alone can't know.
     *
     * @property attributeIds the attributes that don't exist
     */
    data class AttributesNotFound(val attributeIds: Set<AttributeId>): ProductFamilyServiceError
}
