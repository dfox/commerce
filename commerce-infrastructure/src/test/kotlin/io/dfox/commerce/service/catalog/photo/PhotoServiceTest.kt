package io.dfox.commerce.service.catalog.photo

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoType
import io.dfox.commerce.domain.catalog.photo.UnsupportedPhotoType
import io.dfox.commerce.domain.catalog.photo.pngBytes
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.service.RecordingServiceLog
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.catalog.photo.PhotoServiceError.PhotoRefused
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class PhotoServiceTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val serviceLog = RecordingServiceLog()
    private val service = PhotoService(servers.photoStore, serviceLog) { at }

    @Test
    fun testAnUploadedPhotoIsStoredUnderANewIdAndReported() = runBlocking {
        val bytes = pngBytes()

        val id = service.upload(bytes).unwrap()

        assertContentEquals(bytes, assertNotNull(service.findPhoto(id)).bytes())
        assertEquals(listOf(PhotoUploaded(at, id, PhotoType.PNG, bytes.size)), serviceLog.events)
    }

    @Test
    fun testAFileThatIsntAPhotoIsRefusedReportedAndNotStored() = runBlocking {
        val error = service.upload("GIF89a".toByteArray()).getError()

        assertEquals(PhotoRefused(UnsupportedPhotoType), error)
        assertEquals(listOf<ServiceError>(PhotoRefused(UnsupportedPhotoType)), serviceLog.errors)
    }

    @Test
    fun testAnUnknownPhotoIsNotFound() = runBlocking {
        assertNull(service.findPhoto(PhotoId.random()))
    }
}
