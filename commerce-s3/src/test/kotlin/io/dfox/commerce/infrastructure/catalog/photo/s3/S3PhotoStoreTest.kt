package io.dfox.commerce.infrastructure.catalog.photo.s3

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoType
import com.sun.net.httpserver.HttpServer
import kotlinx.coroutines.runBlocking
import java.net.InetSocketAddress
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

    private val servers = mutableListOf<HttpServer>()

    @AfterTest
    fun closeStores() {
        stores.forEach { it.close() }
        servers.forEach { it.stop(0) }
    }

    /**
     * A store at a stand-in server that gives the status and body [answer] chooses for each method
     * and path, for answers SeaweedFS never gives, such as a server error
     */
    private fun storeAnswering(answer: (method: String, path: String) -> Pair<Int, ByteArray>): S3PhotoStore {
        val server = HttpServer.create(InetSocketAddress("localhost", 0), 0)
        server.createContext("/") { exchange ->
            val (status, body) = answer(exchange.requestMethod, exchange.requestURI.path)
            if (exchange.requestMethod == "HEAD") {
                exchange.sendResponseHeaders(status, -1)
            }
            else {
                exchange.sendResponseHeaders(status, body.size.toLong().takeIf { it > 0 } ?: -1)
                exchange.responseBody.use { it.write(body) }
            }
            exchange.close()
        }
        server.start()
        servers.add(server)
        return store(S3Config("http://localhost:${server.address.port}", accessKey = "key", secretKey = "secret", bucket = "photos"))
    }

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

    @Test
    fun `a bucket the store loses is made again by the next save`() = runBlocking {
        // A store that has the bucket, until it loses it after the first photo
        var bucket = true
        var saved = 0
        val store = storeAnswering { _, path ->
            when {
                path == "/photos" -> (200 to ByteArray(0)).also { bucket = true }
                !bucket -> 404 to "NoSuchBucket".toByteArray()
                else -> (200 to ByteArray(0)).also { if (++saved == 1) bucket = false }
            }
        }
        store.save(PhotoId.random(), png)

        store.save(PhotoId.random(), png)

        assertEquals(2, saved)
    }

    @Test
    fun `a bucket the store won't make fails the save`() = runBlocking {
        val store = storeAnswering { _, path -> if (path == "/photos") 500 to "Down".toByteArray() else 404 to "NoSuchBucket".toByteArray() }

        val error = assertFailsWith<IllegalStateException> { store.save(PhotoId.random(), png) }

        assertTrue(error.message.orEmpty().startsWith("The store answered PUT http://localhost"), error.message)
        assertTrue(error.message.orEmpty().endsWith("/photos with 500: Down"), error.message)
    }

    @Test
    fun `a photo the store won't take fails the save`() = runBlocking {
        val store = storeAnswering { _, path -> if (path == "/photos") 200 to ByteArray(0) else 500 to "Down".toByteArray() }
        val id = PhotoId.random()

        val error = assertFailsWith<IllegalStateException> { store.save(id, png) }

        assertTrue(error.message.orEmpty().startsWith("The store answered PUT http://localhost"), error.message)
        assertTrue(error.message.orEmpty().contains("/photos/$id with 500: Down"), error.message)
    }

    @Test
    fun `bytes the store gives that aren't a photo are a bug`() = runBlocking {
        val store = storeAnswering { _, _ -> 200 to "<svg></svg>".toByteArray() }
        val id = PhotoId.random()

        val error = assertFailsWith<IllegalStateException> { store.find(id) }

        assertTrue(error.message.orEmpty().startsWith("Photo $id can't be read"), error.message)
    }

    @Test
    fun `a store that answers with an error fails finding a photo or asking for one`() = runBlocking {
        val store = storeAnswering { _, _ -> 500 to "Down".toByteArray() }

        val _ = assertFailsWith<IllegalStateException> { store.find(PhotoId.random()) }
        val _ = assertFailsWith<IllegalStateException> { store.contains(PhotoId.random()) }
    }
}
