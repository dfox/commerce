package io.dfox.commerce.domain.catalog.photo

/**
 * A file that starts as a PNG does, which is all a photo is checked for, followed by [size] other
 * bytes, so that tests can tell one from another
 */
fun pngBytes(size: Int = 100, fill: Byte = 1): ByteArray =
    byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(size) { fill }
