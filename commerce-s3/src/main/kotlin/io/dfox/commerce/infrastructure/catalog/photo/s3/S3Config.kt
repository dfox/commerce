package io.dfox.commerce.infrastructure.catalog.photo.s3

/**
 * Where the object store is, such as `http://localhost:8333`, the keys that sign requests to it,
 * and the bucket the photos go in, so that one application's photos never meet another's.
 * [region] is part of what's signed, and a store that has no regions, such as SeaweedFS, takes
 * any.
 */
data class S3Config(
    val url: String,
    val accessKey: String,
    val secretKey: String,
    val bucket: String = "commerce-photos",
    val region: String = "us-east-1"
)
