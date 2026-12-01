package io.dfox.commerce.domain.catalog.photo

import io.dfox.commerce.domain.DomainError

/** Why a file can't be a photo */
sealed interface PhotoError : DomainError

/** The file isn't a JPEG, PNG or WebP, judged by its first bytes */
data object UnsupportedPhotoType : PhotoError

/**
 * The file is larger than a photo may be.
 *
 * @property size how many bytes it has
 * @property maxSize the most a photo may have
 */
data class PhotoTooLarge(val size: Int, val maxSize: Int) : PhotoError
