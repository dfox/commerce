package io.dfox.commerce.api

import io.dfox.commerce.domain.catalog.photo.PhotoId
import kotlin.uuid.Uuid

/**
 * One of a product's photos, served at [url]. [alt] says what it shows for someone who can't see
 * it, which is the product's name in the language that the client asked for.
 */
data class Photo(
    val id: Uuid,
    val url: String,
    val alt: String
)

/** What an upload gives, which a product adds by its [id] */
data class UploadedPhoto(val id: Uuid)

/** [version] is the product's version that was read */
data class AddProductPhoto(val version: Int, val photoId: Uuid)

/** [version] is the product's version that was read */
data class RemoveProductPhoto(val version: Int)

/** [photos] holds every one of the product's photos, in their new order. [version] is the one that was read. */
data class ReorderProductPhotos(val version: Int, val photos: List<Uuid>)

/** Where [this] photo is served */
fun PhotoId.url(): String = "/photos/$this"

/** The photos, in their order, each described by [name] */
fun List<PhotoId>.toApi(name: String): List<Photo> = map { photo -> Photo(photo.value, photo.url(), alt = name) }
