package io.dfox.commerce.domain.catalog.photo

/**
 * The kinds of image a photo can be, each with the [mediaType] it's served as, and known by the
 * bytes its files start with, rather than by what an upload says it is
 */
enum class PhotoType(val mediaType: String) {
    JPEG("image/jpeg"),
    PNG("image/png"),
    WEBP("image/webp");

    companion object {
        /** The type whose files start as [bytes] do, or null if it's none of them */
        fun of(bytes: ByteArray): PhotoType? =
            when {
                bytes.startsWith(0xFF, 0xD8, 0xFF) -> JPEG
                bytes.startsWith(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) -> PNG
                // "RIFF", then the file's length, then "WEBP"
                bytes.startsWith(0x52, 0x49, 0x46, 0x46) && bytes.size >= 12 && bytes.copyOfRange(8, 12).startsWith(0x57, 0x45, 0x42, 0x50) -> WEBP
                else -> null
            }

        private fun ByteArray.startsWith(vararg prefix: Int): Boolean =
            size >= prefix.size && prefix.indices.all { i -> this[i] == prefix[i].toByte() }
    }
}
