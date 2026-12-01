package io.dfox.commerce.service.catalog.photo

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.map
import com.github.michaelbull.result.mapError
import com.github.michaelbull.result.onErr
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.photo.PhotoServiceError.PhotoRefused
import io.dfox.commerce.service.now
import kotlin.time.Instant

/**
 * Photos' files. A file is uploaded first, and gets an ID, and then a product adds it by its ID,
 * through the admin service, as a change to the product like any other.
 *
 * @param photoStore where the files are kept
 * @param serviceLog where errors and events are reported
 * @param clock the time, which tests set
 */
class PhotoService(
    private val photoStore: PhotoStore,
    private val serviceLog: ServiceLog,
    private val clock: () -> Instant = ::now
) {
    /**
     * Stores an uploaded file as a new photo, if it's one. It shows nowhere until a product adds it.
     *
     * @param bytes the file
     * @return the new photo's ID, or [PhotoServiceError.PhotoRefused] if the file can't be a photo
     */
    suspend fun upload(bytes: ByteArray): Result<PhotoId, PhotoServiceError> =
        Photo.of(bytes)
            .mapError(::PhotoRefused)
            .map { photo -> store(photo) }
            .onErr { error -> serviceLog.recordError(error) }

    /**
     * Finds a photo's file.
     *
     * @param id the photo's ID
     * @return the photo, or null if there's none
     */
    suspend fun findPhoto(id: PhotoId): Photo? = photoStore.find(id)

    /** Saves [photo] under a new ID and reports it */
    private suspend fun store(photo: Photo): PhotoId {
        val id = PhotoId.random()
        photoStore.save(id, photo)
        serviceLog.recordEvent(PhotoUploaded(clock(), id, photo.type, photo.size))
        return id
    }
}
