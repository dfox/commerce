package io.dfox.commerce.infrastructure.catalog.photo.s3

/**
 * Where the object store is, how to sign requests to it, and which bucket the photos go in.
 *
 * @property url the store's address, such as `http://localhost:8333`
 * @property accessKey the key that names who's signing
 * @property secretKey the key that signs
 * @property bucket the bucket's name, so that one application's photos never meet another's
 * @property region the store's region, which is part of what's signed, where a store that has no
 * regions, such as SeaweedFS, takes any
 */
data class S3Config(
    val url: String,
    val accessKey: String,
    val secretKey: String,
    val bucket: String = "commerce-photos",
    val region: String = "us-east-1"
)
