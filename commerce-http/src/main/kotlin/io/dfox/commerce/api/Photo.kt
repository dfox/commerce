package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.published.PhotoId
import kotlin.uuid.Uuid

/**
 * One of a product's photos. An order's line has just the main one.
 *
 * @property id the photo's ID
 * @property url where it's served
 * @property alt what it shows, for someone who can't see it, which is the product's name in the
 * language that the client asked for
 */
data class Photo(
    val id: Uuid,
    val url: String,
    val alt: String
)

/**
 * What an upload gives.
 *
 * @property id the photo's ID, which a product adds it by
 */
data class UploadedPhoto(val id: Uuid)

/**
 * A request to show a photo after a product's other photos.
 *
 * @property version the product's version that was read
 * @property photoId the photo
 */
data class AddProductPhoto(val version: Int, val photoId: Uuid)

/**
 * A request to stop showing a photo with a product.
 *
 * @property version the product's version that was read
 */
data class RemoveProductPhoto(val version: Int)

/**
 * A request to put a product's photos in a new order.
 *
 * @property version the product's version that was read
 * @property photos every one of the product's photos, in their new order
 */
data class ReorderProductPhotos(val version: Int, val photos: List<Uuid>)

/**
 * Finds where the photo is served.
 *
 * @return its path
 */
fun PhotoId.url(): String = "/photos/$this"

/**
 * Maps a photo for clients.
 *
 * @param name what it's described by
 * @return its [Photo]
 */
fun PhotoId.toApi(name: String): Photo = Photo(value, url(), alt = name)

/**
 * Maps photos for clients.
 *
 * @param name what each is described by
 * @return each [Photo], in their order
 */
fun List<PhotoId>.toApi(name: String): List<Photo> = map { photo -> photo.toApi(name) }
