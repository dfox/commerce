package io.dfox.commerce.domain.catalog.photo

import io.dfox.commerce.domain.catalog.published.PhotoId

/**
 * Where photos' files are kept. They're too large for a topic, which would keep every one on every
 * node for good, so they go in a store of their own, and a product's events hold only their IDs.
 * A photo is never removed, since an older version of a product, such as one a cart shows, can
 * still show it.
 */
interface PhotoStore {
    /** Keeps [photo] as [id], which must be new */
    suspend fun save(id: PhotoId, photo: Photo)

    /** The photo kept as [id], or null if there's none */
    suspend fun find(id: PhotoId): Photo?

    /** Whether a photo is kept as [id], without reading it */
    suspend fun contains(id: PhotoId): Boolean
}
