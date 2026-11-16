package io.dfox.commerce.infrastructure.cluster

import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.StoreClaims
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Which node owns each stream, by its address, kept in the [store] that every node shares, so that
 * each can find the others. A node records each stream it takes over as [self], fenced by the
 * epoch it claimed it with, as any write for a stream it owns is, so one that lost a stream
 * without knowing can't record itself as its owner again. Lookups are kept, and a caller that finds one out of date forgets it.
 */
class StreamOwners(
    private val ownership: Ownership,
    private val store: Store,
    private val self: String
) {
    private val registering = Mutex()

    // The streams this node has recorded itself as owning, each with the epoch it claimed it with
    private val registered = mutableMapOf<String, Long>()

    private val known = ConcurrentHashMap<String, String>()

    /**
     * Records this node as the owner of each stream it has taken over since it last did, and
     * forgets that it owned those it has lost
     */
    suspend fun register() {
        registering.withLock {
            val owned = ownership.owned() ?: return
            owned.forEach { (stream, epoch) ->
                if (registered[stream] != epoch) {
                    store.write(StoreChanges().put(OWNERS, stream, self).fence(StoreClaims.LOG, stream, epoch))
                    registered[stream] = epoch
                    known[stream] = self
                }
            }
            // This node was the owner it knew of, so forget it, or a request would be sent back here
            (registered.keys - owned.keys).forEach(::forget)
            registered.keys.retainAll(owned.keys)
        }
    }

    /** The address of the node that owns [stream], or null if none has recorded itself yet */
    suspend fun ownerOf(stream: String): String? =
        known[stream] ?: store.find(OWNERS, stream)?.also { known[stream] = it }

    /** Forgets [stream]'s owner, which turned out to be out of date, so it's read again */
    fun forget(stream: String) {
        val _ = known.remove(stream)
    }

    companion object {
        val OWNERS = ValueSpec<String>("stream-owners")
    }
}
