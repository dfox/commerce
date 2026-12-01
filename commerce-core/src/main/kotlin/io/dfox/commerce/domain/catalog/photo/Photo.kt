package io.dfox.commerce.domain.catalog.photo

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result

/**
 * An image file a product can show. Only [of] can make one, so one that exists is a JPEG, PNG or
 * WebP of at most [MAX_SIZE] bytes. A photo never changes once it's stored, so a product that
 * shows another picture shows another photo.
 *
 * @property type the kind of image it is
 */
class Photo private constructor(val type: PhotoType, private val content: ByteArray) {
    /** How many bytes the file has */
    val size: Int
        get() = content.size

    /**
     * Reads the file.
     *
     * @return the file's bytes, as a copy, since an array can be changed
     */
    fun bytes(): ByteArray = content.copyOf()

    /** Makes photos from uploaded files */
    companion object {
        /** The most bytes a photo's file may have, which is 5 MB */
        const val MAX_SIZE = 5 * 1024 * 1024

        /**
         * Makes a photo from an uploaded file, judging its type by its first bytes rather than by
         * what the upload says it is, which a browser guesses from the file's name.
         *
         * @param bytes the file
         * @return the photo, or [UnsupportedPhotoType] or [PhotoTooLarge]
         */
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
