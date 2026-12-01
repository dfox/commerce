package io.dfox.commerce.service.catalog.photo

import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoType
import io.dfox.commerce.service.ServiceEvent
import kotlin.time.Instant

/** Something the photo service did, which it reports to its [io.dfox.commerce.service.ServiceLog] */
sealed interface PhotoServiceEvent : ServiceEvent

/**
 * A file was stored as a new photo. It shows nowhere until a product adds it, and the store is the
 * only place it's kept, so this is the record that it was uploaded.
 *
 * @property photoId the photo's ID
 * @property type the kind of image it is
 * @property size how many bytes it has
 */
data class PhotoUploaded(
    override val createdAt: Instant,
    val photoId: PhotoId,
    val type: PhotoType,
    val size: Int
): PhotoServiceEvent
