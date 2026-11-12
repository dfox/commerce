package io.dfox.commerce.infrastructure.messaging

/**
 * Which streams of every log this node owns, so that it alone saves the entities whose keys land
 * in them, and writes their copy to the store. A stream is a partition, named as positions name
 * it, such as "p7", and a node that owns it owns that partition of every topic. A node claims each
 * stream it takes over, which gives it an epoch later than any before, and writes a claim marker
 * with it to every log before it owns the stream. See docs/cluster.md.
 */
interface Ownership {
    /**
     * The streams this node owns now, each with the epoch it claimed it with, or null if it owns
     * every stream, as a node on its own does
     */
    fun owned(): Map<String, Long>?

    /**
     * Whether [epoch] is still the latest claim on [stream]. A node asks after the log has a
     * record it wrote: if no later claim has been made by then, any later claim marker comes after
     * the record, so readers keep it.
     */
    suspend fun holds(stream: String, epoch: Long): Boolean
}

/** Whether this node owns [stream] now */
fun Ownership.owns(stream: String): Boolean = owned()?.containsKey(stream) ?: true

/** A node on its own, which owns every stream, so no one can claim one from it */
object SoleOwner : Ownership {
    override fun owned(): Map<String, Long>? = null

    override suspend fun holds(stream: String, epoch: Long): Boolean = true
}
