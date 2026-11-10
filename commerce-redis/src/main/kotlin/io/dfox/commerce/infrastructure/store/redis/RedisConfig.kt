package io.dfox.commerce.infrastructure.store.redis

/**
 * Where Redis is, such as `redis://localhost:6379`. Every key is named with [prefix], so that one
 * application's keys never meet another's.
 */
data class RedisConfig(
    val url: String,
    val prefix: String = "commerce:"
)
