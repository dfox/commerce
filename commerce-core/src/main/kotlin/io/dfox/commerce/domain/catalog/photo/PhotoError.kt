package io.dfox.commerce.domain.catalog.photo

import io.dfox.commerce.domain.DomainError

sealed interface PhotoError : DomainError

/** The file isn't a JPEG, PNG or WebP, judged by its first bytes */
data object UnsupportedPhotoType : PhotoError

data class PhotoTooLarge(val size: Int, val maxSize: Int) : PhotoError
