package io.dfox.commerce.infrastructure.catalog.photo.s3

import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.service.now
import kotlinx.coroutines.future.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Instant

/**
 * Photos as objects in a bucket on an S3-compatible store, each named by its ID, with requests
 * signed by [RequestSigner] at the time [clock] gives. The bucket is made the first time a photo
 * is saved, by whichever node gets there first.
 */
class S3PhotoStore(
    private val config: S3Config,
    private val clock: () -> Instant = ::now
) : PhotoStore, AutoCloseable {

    private val base = config.url.trimEnd('/') + "/" + config.bucket

    private val client = HttpClient.newHttpClient()

    private val signer = RequestSigner(config.accessKey, config.secretKey, config.region)

    private val creating = Mutex()

    // Only touched under the lock, once the bucket is known to exist
    private var created = false

    override suspend fun save(id: PhotoId, photo: Photo) {
        ensureCreated()
        val response = send("PUT", "/$id", photo.bytes(), contentType = photo.type.mediaType)
        if (response.statusCode() != 200) {
            throw IllegalStateException("The store answered PUT $base/$id with ${response.statusCode()}: ${String(response.body())}")
        }
    }

    override suspend fun find(id: PhotoId): Photo? {
        val response = send("GET", "/$id", body = null)
        return when (response.statusCode()) {
            200 -> Photo.of(response.body()).getOrElse { error -> throw IllegalStateException("Photo $id can't be read: $error") }
            // No such photo, or no bucket yet, since nothing has been saved
            404 -> null
            else -> throw IllegalStateException("The store answered GET $base/$id with ${response.statusCode()}: ${String(response.body())}")
        }
    }

    override suspend fun contains(id: PhotoId): Boolean {
        val response = send("HEAD", "/$id", body = null)
        return when (response.statusCode()) {
            200 -> true
            404 -> false
            else -> throw IllegalStateException("The store answered HEAD $base/$id with ${response.statusCode()}")
        }
    }

    /** Makes the bucket unless this store has seen it already */
    private suspend fun ensureCreated() = creating.withLock {
        if (!created) {
            val response = send("PUT", "", body = null)
            // A bucket that's already there, made by another node or an earlier start, answers 409
            if (response.statusCode() != 200 && response.statusCode() != 409) {
                throw IllegalStateException("The store answered PUT $base with ${response.statusCode()}: ${String(response.body())}")
            }
            created = true
        }
    }

    private suspend fun send(method: String, path: String, body: ByteArray?, contentType: String? = null): HttpResponse<ByteArray> {
        val uri = URI.create(base + path)
        val request = HttpRequest.newBuilder(uri)
            .method(method, body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody())
            .apply { contentType?.let { header("Content-Type", it) } }
            .apply { signer.headersFor(method, uri, body ?: ByteArray(0), clock()).forEach { (name, value) -> header(name, value) } }
            .build()
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
    }

    override fun close() = client.close()
}
