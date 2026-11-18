package io.dfox.commerce.service.catalog.photo

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.photo.PhotoType
import io.dfox.commerce.domain.catalog.photo.UnsupportedPhotoType
import io.dfox.commerce.domain.catalog.photo.pngBytes
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.photo.PhotoServiceError.PhotoRefused
import io.dfox.commerce.service.coVerifyCalled
import io.mockk.coEvery
import io.mockk.mockk
import io.mockk.slot
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class PhotoServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val photoStore = mockk<PhotoStore>(relaxed = true)
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = PhotoService(photoStore, serviceLog) { at }

    @Test
    fun testAnUploadedPhotoIsStoredUnderANewIdAndReported() = runBlocking {
        val bytes = pngBytes()
        val stored = slot<Photo>()
        coEvery { photoStore.save(any(), capture(stored)) } returns Unit

        val id = service.upload(bytes).unwrap()

        coVerifyCalled { photoStore.save(id, any()) }
        assertEquals(PhotoType.PNG, stored.captured.type)
        assertContentEquals(bytes, stored.captured.bytes())
        coVerifyCalled { serviceLog.recordEvent(PhotoUploaded(at, id, PhotoType.PNG, bytes.size)) }
    }

    @Test
    fun testAFileThatIsntAPhotoIsRefusedReportedAndNotStored() = runBlocking {
        val error = service.upload("GIF89a".toByteArray()).getError()

        assertEquals(PhotoRefused(UnsupportedPhotoType), error)
        coVerifyCalled { serviceLog.recordError(PhotoRefused(UnsupportedPhotoType)) }
        coVerifyCalled(times = 0) { photoStore.save(any(), any()) }
    }

    @Test
    fun testAnUnknownPhotoIsNotFound() = runBlocking {
        val id = PhotoId.random()
        coEvery { photoStore.find(id) } returns null

        assertNull(service.findPhoto(id))
    }
}
