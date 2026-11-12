package io.dfox.commerce.infrastructure.messaging

import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * A fixed set of locks, one chosen for each key by its hash, so that work on the same key takes
 * turns without keeping a lock for every key ever seen. Two keys can share a lock, which only makes
 * one wait for the other, so whoever holds one must never take another from the same set.
 */
class StripedLocks(size: Int = SIZE) {

    private val locks = List(size) { Mutex() }

    suspend fun <T> withLock(key: Any, block: suspend () -> T): T =
        locks[key.hashCode().mod(locks.size)].withLock { block() }

    companion object {
        const val SIZE = 256
    }
}
