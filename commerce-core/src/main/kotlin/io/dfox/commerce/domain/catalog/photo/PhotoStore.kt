package io.dfox.commerce.domain.catalog.photo

import io.dfox.commerce.domain.catalog.published.PhotoId

/**
 * Where photos' files are kept. They're too large for a topic, which would keep every one on every
 * node for good, so they go in a store of their own, and a product's events hold only their IDs.
 * A photo is never removed, since an older version of a product, such as one a cart shows, can
 * still show it.
 */
interface PhotoStore {
    /**
     * Keeps a photo.
     *
     * @param id the photo's ID, which must be new
     * @param photo the photo
     */
    suspend fun save(id: PhotoId, photo: Photo)

    /**
     * Finds a photo.
     *
     * @param id the photo's ID
     * @return the photo, or null if none is kept as [id]
     */
    suspend fun find(id: PhotoId): Photo?

    /**
     * Says whether a photo is kept, without reading it, such as before a product adds it.
     *
     * @param id the photo's ID
     * @return true if a photo is kept as [id]
     */
    suspend fun contains(id: PhotoId): Boolean
}
