package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.catalog.attribute.AttributeError
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.family.ProductFamilyError
import io.dfox.commerce.domain.catalog.product.ProductError
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError

/**
 * What the admin service can't do. What the catalog or the stock refused is passed on as it was,
 * and the rest are what only the service knows, such as every problem with a product's values.
 */
sealed interface AdminServiceError : ServiceError {
    /**
     * The catalog refused the change, or the product wasn't found, as the domain reports it.
     *
     * @property error why
     */
    data class ProductRefused(val error: ProductError): AdminServiceError

    /**
     * The product's family refused its new values, as the domain reports it.
     *
     * @property error why
     */
    data class FamilyRefused(val error: ProductFamilyError): AdminServiceError

    /**
     * The catalog refused the change to an attribute, or the attribute wasn't found, as the domain
     * reports it.
     *
     * @property error why
     */
    data class AttributeRefused(val error: AttributeError): AdminServiceError

    /**
     * The stock refused the change, as the domain reports it.
     *
     * @property error why
     */
    data class InventoryRefused(val error: InventoryError): AdminServiceError

    /**
     * A product isn't valid.
     *
     * @property errors every problem, each under its field, so that they can all be fixed at once
     */
    data class InvalidProduct(val errors: List<ValidationError>): AdminServiceError

    /**
     * An attribute's names aren't valid.
     *
     * @property errors every problem, each under its field
     */
    data class InvalidAttribute(val errors: List<ValidationError>): AdminServiceError

    /**
     * A product was given values for attributes that don't exist, which the product alone can't
     * know.
     *
     * @property attributeIds the attributes that don't exist
     */
    data class AttributesNotFound(val attributeIds: Set<AttributeId>): AdminServiceError

    /**
     * A product was given photos that were never uploaded, which the product alone can't know.
     *
     * @property photoIds the photos that were never uploaded
     */
    data class PhotosNotFound(val photoIds: Set<PhotoId>): AdminServiceError

    /**
     * There isn't enough stock to remove. Unlike the domain's, this names the product, so that the
     * message can say which it is.
     *
     * @property shortages each product that's short
     */
    data class InsufficientStock(val shortages: List<ProductShortage>): AdminServiceError
}
