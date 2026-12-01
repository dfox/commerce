package io.dfox.commerce.service.inventory

import io.dfox.commerce.domain.inventory.InventoryError
import io.dfox.commerce.service.ServiceError

/** What the inventory service can't do now, so the event that asked for it is handled again later */
sealed interface InventoryServiceError : ServiceError {
    /**
     * The stock refused the change, as the domain reports it.
     *
     * @property error why
     */
    data class InventoryRefused(val error: InventoryError): InventoryServiceError
}
