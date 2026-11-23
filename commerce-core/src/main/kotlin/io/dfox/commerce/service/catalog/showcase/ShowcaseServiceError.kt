package io.dfox.commerce.service.catalog.showcase

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseError
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.service.ServiceError

/** What the showcase service can't do */
sealed interface ShowcaseServiceError : ServiceError {
    /** The catalog refused the change, as the domain reports it */
    data class ShowcaseRefused(val error: ShowcaseError): ShowcaseServiceError

    /** No showcase has [name], which the domain, finding showcases by ID, can't say */
    data class ShowcaseNotFound(val name: ShowcaseName): ShowcaseServiceError

    /** A showcase was given a product that doesn't exist, which the showcase alone can't know */
    data class ProductNotFound(val productId: ProductId): ShowcaseServiceError
}
