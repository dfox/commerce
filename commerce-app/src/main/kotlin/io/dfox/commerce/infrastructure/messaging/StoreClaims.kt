package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.infrastructure.store.Store

/**
 * Claims on streams kept in [store], which every node shares and which outlives them, so each
 * claim's epoch is later than any before. A node fences each write it makes to the store for a
 * stream with the epoch it claimed it with, under [LOG], so the log and the store refuse a node
 * that lost the stream alike.
 */
class StoreClaims(private val store: Store) : StreamClaims {
    override suspend fun claim(stream: String): Long = store.claim(LOG, stream)

    override suspend fun latest(stream: String): Long = store.findEpoch(LOG, stream)

    companion object {
        /** What claims on streams are kept under in the store, and every fence names */
        const val LOG = "streams"
    }
}
