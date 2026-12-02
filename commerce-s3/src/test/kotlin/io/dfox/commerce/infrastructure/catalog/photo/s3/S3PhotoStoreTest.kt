package io.dfox.commerce.infrastructure.catalog.photo.s3

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoType
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.uuid.Uuid

/** Photos on a real S3 store, SeaweedFS, in a container */
class S3PhotoStoreTest {

    private val stores = mutableListOf<S3PhotoStore>()

    @AfterTest
    fun closeStores() = stores.forEach { it.close() }

    private fun store(config: S3Config = S3TestServer.config(bucket = "test-${Uuid.random()}")) =
        S3PhotoStore(config).also { stores.add(it) }

    // The smallest file a PNG can start with, and some bytes after it
    private val png = Photo.of(byteArrayOf(0x89.toByte(), 0x50, 0x4E, 0x47, 0x0D, 0x0A, 0x1A, 0x0A) + ByteArray(1000) { it.toByte() }).unwrap()

    @Test
    fun `a saved photo is found with its bytes and type`() = runBlocking {
        val store = store()
        val id = PhotoId.random()

        store.save(id, png)

        assertTrue(store.contains(id))
        val found = assertNotNull(store.find(id))
        assertEquals(PhotoType.PNG, found.type)
        assertContentEquals(png.bytes(), found.bytes())
    }

    @Test
    fun `an unknown photo is not found before or after the bucket is made`() = runBlocking {
        val store = store()

        assertNull(store.find(PhotoId.random()))
        assertFalse(store.contains(PhotoId.random()))
        store.save(PhotoId.random(), png)
        assertNull(store.find(PhotoId.random()))
        assertFalse(store.contains(PhotoId.random()))
    }

    @Test
    fun `a store made again on the same bucket finds what was saved`(): Unit = runBlocking {
        val config = S3TestServer.config(bucket = "test-${Uuid.random()}")
        val id = PhotoId.random()
        store(config).save(id, png)

        // As another node, or after a restart, with the bucket already there
        val again = store(config)
        again.save(PhotoId.random(), png)

        assertNotNull(again.find(id))
    }

    @Test
    fun `a request signed with the wrong key is refused`() = runBlocking {
        val store = store(S3TestServer.config(bucket = "test-${Uuid.random()}").copy(secretKey = "wrong"))

        val _ = assertFailsWith<IllegalStateException> { store.save(PhotoId.random(), png) }
    }
}
