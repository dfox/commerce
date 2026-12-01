package io.dfox.commerce.infrastructure.catalog.photo.s3

import java.net.URI
import java.security.MessageDigest
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.HexFormat
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.time.Instant
import kotlin.time.toJavaInstant

/**
 * Signs requests to an S3 store as AWS Signature Version 4 says, which every S3-compatible store
 * checks. The request is written out in a fixed form, hashed, and signed with a key derived from
 * the secret key for the day, region and service, so a signature can't be reused for another
 * request, and is only good for a few minutes either side of when it was made.
 *
 * @param accessKey the key that names who's signing
 * @param secretKey the key that signs
 * @param region the store's region, which is part of what's signed
 */
internal class RequestSigner(
    private val accessKey: String,
    private val secretKey: String,
    private val region: String
) {
    /**
     * Signs a request.
     *
     * @param method the request's method, such as "PUT"
     * @param uri where it goes
     * @param body what it sends, which is empty for none
     * @param at when it's made
     * @return the headers to send with it, which sign it
     */
    fun headersFor(method: String, uri: URI, body: ByteArray, at: Instant): List<Pair<String, String>> {
        val time = at.toJavaInstant().atOffset(ZoneOffset.UTC)
        val dateTime = time.format(DATE_TIME)
        val date = time.format(DATE)
        val bodyHash = hex(sha256(body))
        // Lower case and in order by name, as the signature has them
        val signed = listOf(
            "host" to hostOf(uri),
            "x-amz-content-sha256" to bodyHash,
            "x-amz-date" to dateTime
        )
        val signedNames = signed.joinToString(";") { (name, _) -> name }
        val request = listOf(
            method,
            uri.rawPath,
            uri.rawQuery.orEmpty(),
            signed.joinToString("") { (name, value) -> "$name:$value\n" },
            signedNames,
            bodyHash
        ).joinToString("\n")
        val scope = "$date/$region/$SERVICE/aws4_request"
        val toSign = listOf(ALGORITHM, dateTime, scope, hex(sha256(request.toByteArray()))).joinToString("\n")
        val key = listOf(date, region, SERVICE, "aws4_request").fold("AWS4$secretKey".toByteArray(), ::hmac)
        val signature = hex(hmac(key, toSign))
        return listOf(
            "x-amz-content-sha256" to bodyHash,
            "x-amz-date" to dateTime,
            "Authorization" to "$ALGORITHM Credential=$accessKey/$scope, SignedHeaders=$signedNames, Signature=$signature"
        )
    }

    /** The Host header as the JDK's client sends it, with the port only when the URI has one */
    private fun hostOf(uri: URI): String = if (uri.port == -1) uri.host else "${uri.host}:${uri.port}"

    private fun sha256(bytes: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(bytes)

    private fun hmac(key: ByteArray, text: String): ByteArray =
        Mac.getInstance(HMAC).apply { init(SecretKeySpec(key, HMAC)) }.doFinal(text.toByteArray())

    private fun hex(bytes: ByteArray): String = HexFormat.of().formatHex(bytes)

    private companion object {
        const val ALGORITHM = "AWS4-HMAC-SHA256"
        const val HMAC = "HmacSHA256"
        const val SERVICE = "s3"
        val DATE_TIME: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss'Z'")
        val DATE: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd")
    }
}
