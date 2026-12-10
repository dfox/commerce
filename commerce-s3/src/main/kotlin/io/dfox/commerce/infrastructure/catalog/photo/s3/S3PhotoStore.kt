package io.dfox.commerce.infrastructure.catalog.photo.s3

import com.github.michaelbull.result.getOrThrow
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.service.now
import kotlinx.coroutines.future.await
import java.net.URI
import java.net.http.HttpClient
import java.net.http.HttpRequest
import java.net.http.HttpResponse
import kotlin.time.Instant

/**
 * Photos as objects in a bucket on an S3-compatible store, each named by its ID. The bucket is made
 * when a photo is saved and the store says it isn't there, as the first time, or after the store lost
 * it, by whichever node gets there first.
 *
 * @param config where the store is, how to sign requests to it, and the bucket
 * @param clock the time, which requests are signed at
 */
class S3PhotoStore(
    private val config: S3Config,
    private val clock: () -> Instant = ::now
) : PhotoStore, AutoCloseable {

    private val base = config.url.trimEnd('/') + "/" + config.bucket

    private val client = HttpClient.newHttpClient()

    private val signer = RequestSigner(config.accessKey, config.secretKey, config.region)

    /** Puts the photo in the bucket under its ID, making the bucket and putting it again if the bucket isn't there */
    override suspend fun save(id: PhotoId, photo: Photo) {
        val first = put(id, photo)
        val response = if (first.statusCode() == 404) {
            // No bucket, as the first time, or after the store lost it
            makeBucket()
            put(id, photo)
        }
        else {
            first
        }
        if (response.statusCode() != 200) {
            throw IllegalStateException("The store answered PUT $base/$id with ${response.statusCode()}: ${String(response.body())}")
        }
    }

    /** Gets the photo from the bucket, where no bucket yet means no photo, since nothing has been saved */
    override suspend fun find(id: PhotoId): Photo? {
        val response = send("GET", "/$id", body = null)
        return when (response.statusCode()) {
            200 -> Photo.of(response.body()).getOrThrow { error -> IllegalStateException("Photo $id can't be read: $error") }
            // No such photo, or no bucket yet, since nothing has been saved
            404 -> null
            else -> throw IllegalStateException("The store answered GET $base/$id with ${response.statusCode()}: ${String(response.body())}")
        }
    }

    /** Asks the store whether the bucket has the photo, without reading it */
    override suspend fun contains(id: PhotoId): Boolean {
        val response = send("HEAD", "/$id", body = null)
        return when (response.statusCode()) {
            200 -> true
            404 -> false
            else -> throw IllegalStateException("The store answered HEAD $base/$id with ${response.statusCode()}")
        }
    }

    /** Puts [photo] in the bucket under [id] */
    private suspend fun put(id: PhotoId, photo: Photo): HttpResponse<ByteArray> =
        send("PUT", "/$id", photo.bytes(), contentType = photo.type.mediaType)

    /** Makes the bucket */
    private suspend fun makeBucket() {
        val response = send("PUT", "", body = null)
        // A bucket that's already there, made by another node at the same moment, answers 409
        if (response.statusCode() != 200 && response.statusCode() != 409) {
            throw IllegalStateException("The store answered PUT $base with ${response.statusCode()}: ${String(response.body())}")
        }
    }

    /** Sends a request to the bucket, signed now */
    private suspend fun send(method: String, path: String, body: ByteArray?, contentType: String? = null): HttpResponse<ByteArray> {
        val uri = URI.create(base + path)
        val request = HttpRequest.newBuilder(uri)
            .method(method, body?.let { HttpRequest.BodyPublishers.ofByteArray(it) } ?: HttpRequest.BodyPublishers.noBody())
            .apply { contentType?.let { header("Content-Type", it) } }
            .apply { signer.headersFor(method, uri, body ?: ByteArray(0), clock()).forEach { (name, value) -> header(name, value) } }
            .build()
        return client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray()).await()
    }

    /** Closes the HTTP client */
    override fun close() = client.close()
}
