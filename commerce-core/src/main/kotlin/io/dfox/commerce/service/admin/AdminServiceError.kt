package io.dfox.commerce.service.admin

import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.domain.product.ProductError
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.ServiceError

/**
 * What the admin service can't do. What the catalogue or the stock refused is passed on as it was,
 * and the rest are what only the service knows, such as every problem with a product's values.
 */
sealed interface AdminServiceError : ServiceError {
    /** The catalogue refused the change, or the product wasn't found, as the domain reports it */
    data class ProductRefused(val error: ProductError): AdminServiceError

    /** The stock refused the change, as the domain reports it */
    data class InventoryRefused(val error: InventoryError): AdminServiceError

    /** Lists every problem, each tagged with its field, so that they can all be fixed at once. */
    data class InvalidProduct(val errors: List<ValidationError>): AdminServiceError

    /** Unlike the domain's, this names the product, so that the message can say which it is */
    data class InsufficientStock(val shortages: List<ProductShortage>): AdminServiceError
}
