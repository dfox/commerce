package io.dfox.commerce.seed

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.photo.PhotoType
import java.io.ByteArrayInputStream
import javax.imageio.ImageIO
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull

class PlaceholderPhotosTest {

    @Test
    fun testAPlaceholderIsAPhotoThatCanBeRead() {
        val bytes = PlaceholderPhotos.of(
            "KIT-1001",
            "Ceramic Pour-Over Coffee Dripper"
        )


        assertEquals(PhotoType.PNG, Photo.of(bytes).unwrap().type)
        val image = assertNotNull(ImageIO.read(ByteArrayInputStream(bytes)))
        assertEquals(800, image.width)
        assertEquals(600, image.height)
    }

    @Test
    fun testTheSameKeyAlwaysGivesTheSamePictureAndAnotherKeyAnotherColour() {
        val first = PlaceholderPhotos.of("KIT-1001", "Lamp")

        assertContentEquals(first, PlaceholderPhotos.of("KIT-1001", "Lamp"))
        assertFalse(first.contentEquals(PlaceholderPhotos.of("HOM-2001", "Lamp")))
    }
}
