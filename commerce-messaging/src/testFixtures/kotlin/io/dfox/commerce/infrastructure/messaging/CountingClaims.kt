package io.dfox.commerce.infrastructure.messaging

import java.util.concurrent.ConcurrentHashMap

/** Claims counted in memory, as a store shared by every node would count them */
class CountingClaims : StreamClaims {
    private val epochs = ConcurrentHashMap<String, Long>()

    override suspend fun claim(stream: String): Long = epochs.merge(stream, 1L, Long::plus) ?: 1L

    override suspend fun latest(stream: String): Long = epochs[stream] ?: EventLog.UNFENCED
}
