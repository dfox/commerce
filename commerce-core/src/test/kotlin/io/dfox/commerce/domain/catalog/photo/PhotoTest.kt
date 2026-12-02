package io.dfox.commerce.domain.catalog.photo

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertContentEquals

class PhotoTest {

    private fun bytes(vararg start: Int, size: Int = 16) = ByteArray(size).also { bytes -> start.forEachIndexed { i, b -> bytes[i] = b.toByte() } }

    private val png = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A)

    @Test
    fun `a photos type comes from its first bytes`() {
        assertEquals(PhotoType.JPEG, Photo.of(bytes(0xFF, 0xD8, 0xFF)).unwrap().type)
        assertEquals(PhotoType.PNG, Photo.of(png).unwrap().type)
        assertEquals(PhotoType.WEBP, Photo.of(bytes(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x45, 0x42, 0x50)).unwrap().type)
    }

    @Test
    fun `a file that is none of the types is refused`() {
        listOf(ByteArray(0), "GIF89a".toByteArray(), "<svg></svg>".toByteArray(), bytes(0x52, 0x49, 0x46, 0x46, size = 8), bytes(0x52, 0x49, 0x46, 0x46, 0, 0, 0, 0, 0x57, 0x41, 0x56, 0x45)).forEach { file ->
            assertEquals(UnsupportedPhotoType, Photo.of(file).getError())
        }
    }

    @Test
    fun `a file over the limit is refused`() {
        val large = bytes(0x89, 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A, size = Photo.MAX_SIZE + 1)

        assertEquals(PhotoTooLarge(Photo.MAX_SIZE + 1, Photo.MAX_SIZE), Photo.of(large).getError())
    }

    @Test
    fun `changing the bytes it was made from or gave does not change it`() {
        val file = png.copyOf()
        val photo = Photo.of(file).unwrap()

        file[0] = 0
        photo.bytes()[1] = 0

        assertContentEquals(png, photo.bytes())
    }
}
