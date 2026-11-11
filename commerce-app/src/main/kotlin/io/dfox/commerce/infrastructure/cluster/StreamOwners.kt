package io.dfox.commerce.infrastructure.cluster

import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.StoreChanges
import io.dfox.commerce.infrastructure.store.ValueSpec
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.concurrent.ConcurrentHashMap

/**
 * Which node owns each stream, by its address, kept in the [store] that every node shares, so that
 * each can find the others. A node records each stream it takes over as [self], fenced by a claim
 * as any write for a stream it owns is, so one that lost a stream without knowing can't record
 * itself as its owner again. Lookups are kept, and a caller that finds one out of date forgets it.
 */
class StreamOwners(
    private val ownership: Ownership,
    private val store: Store,
    private val self: String
) {
    private val registering = Mutex()

    // The streams this node has recorded itself as owning, each with the number it took it over as
    private val registered = mutableMapOf<String, Long>()

    private val known = ConcurrentHashMap<String, String>()

    /** Records this node as the owner of each stream it has taken over since it last did */
    suspend fun register() {
        registering.withLock {
            val owned = ownership.owned() ?: return
            owned.forEach { (stream, takenOver) ->
                if (registered[stream] != takenOver) {
                    val epoch = store.claim(LOG, stream)
                    store.write(StoreChanges().put(OWNERS, stream, self).fence(LOG, stream, epoch))
                    registered[stream] = takenOver
                    known[stream] = self
                }
            }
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

        /** What claims fence the record of each stream's owner under, as a log's do */
        const val LOG = "stream-owners"
    }
}
