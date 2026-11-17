package io.dfox.commerce.service.catalog.photo

import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoType
import io.dfox.commerce.service.ServiceEvent
import kotlin.time.Instant

sealed interface PhotoServiceEvent : ServiceEvent

/**
 * A file of [size] bytes was stored as [photoId]. It shows nowhere until a product adds it, and
 * the store is the only place it's kept, so this is the record that it was uploaded.
 */
data class PhotoUploaded(
    override val createdAt: Instant,
    val photoId: PhotoId,
    val type: PhotoType,
    val size: Int
): PhotoServiceEvent
