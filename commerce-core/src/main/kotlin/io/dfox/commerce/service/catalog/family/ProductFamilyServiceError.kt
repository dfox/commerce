package io.dfox.commerce.service.catalog.family

import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamilyError
import io.dfox.commerce.domain.catalog.product.ProductError
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.validation.ValidationError

/** What the product family service can't do */
sealed interface ProductFamilyServiceError : ServiceError {
    /** The family refused the change, as the domain reports it */
    data class FamilyRefused(val error: ProductFamilyError): ProductFamilyServiceError

    /** The product refused to join the family, as the domain reports it */
    data class ProductRefused(val error: ProductError): ProductFamilyServiceError

    data class InvalidValues(val errors: List<ValidationError>): ProductFamilyServiceError

    /** Lists every problem with a new variant, each tagged with its field */
    data class InvalidProduct(val errors: List<ValidationError>): ProductFamilyServiceError

    /** No product has [sku], which the domain, adding products by ID, can't say */
    data class SkuNotFound(val sku: String): ProductFamilyServiceError

    /** A family was given attributes that don't exist, which the family alone can't know */
    data class AttributesNotFound(val attributeIds: Set<AttributeId>): ProductFamilyServiceError
}
