package io.dfox.commerce.domain.catalog.photo

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result

/**
 * An image file a product can show, which only [of] can make, so one that exists is a JPEG, PNG or
 * WebP of at most [MAX_SIZE] bytes. A photo never changes once it's stored, so a product that
 * shows another picture shows another photo.
 */
class Photo private constructor(val type: PhotoType, private val content: ByteArray) {
    val size: Int
        get() = content.size

    /** The file's bytes, as a copy, since an array can be changed */
    fun bytes(): ByteArray = content.copyOf()

    companion object {
        const val MAX_SIZE = 5 * 1024 * 1024

        fun of(bytes: ByteArray): Result<Photo, PhotoError> {
            val type = PhotoType.of(bytes) ?: return Err(UnsupportedPhotoType)
            return if (bytes.size > MAX_SIZE) {
                Err(PhotoTooLarge(bytes.size, MAX_SIZE))
            }
            else {
                Ok(Photo(type, bytes.copyOf()))
            }
        }
    }
}
