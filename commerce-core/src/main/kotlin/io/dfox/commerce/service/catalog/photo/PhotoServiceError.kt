package io.dfox.commerce.service.catalog.photo

import io.dfox.commerce.domain.catalog.photo.PhotoError
import io.dfox.commerce.service.ServiceError

/** What the photo service can't do */
sealed interface PhotoServiceError : ServiceError {
    /**
     * The file isn't one a photo can be, as the domain reports it.
     *
     * @property error why
     */
    data class PhotoRefused(val error: PhotoError): PhotoServiceError
}
