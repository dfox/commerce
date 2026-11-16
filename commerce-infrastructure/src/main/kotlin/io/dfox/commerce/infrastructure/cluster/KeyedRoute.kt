package io.dfox.commerce.infrastructure.cluster

import io.ktor.http.HttpMethod

/**
 * A route that changes one key, written as Ktor writes it, such as `/cart/{id}/items`, with
 * [key] naming the segment that holds it. Every topic's key is an ID as text, and every topic puts
 * a key in the same partition, so the ID says which node owns what the request saves.
 */
data class KeyedRoute(val method: HttpMethod, val path: String, val key: String = "id") {

    private val segments = path.trim('/').split('/')

    private val keyAt = segments.indexOf("{$key}")

    init {
        require(keyAt >= 0) { "$path has no {$key} segment" }
    }

    /** The key in a request for [method] and [requestPath], or null if it isn't for this route */
    fun keyOf(method: HttpMethod, requestPath: String): String? {
        val parts = requestPath.trim('/').split('/')
        val matches = method == this.method &&
            parts.size == segments.size &&
            segments.zip(parts).all { (segment, part) -> segment.startsWith('{') || segment == part }
        return if (matches) parts[keyAt] else null
    }
}
