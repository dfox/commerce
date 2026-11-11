package io.dfox.commerce.infrastructure.messaging

/**
 * Which streams of every log this node owns, so that it alone saves the entities whose keys land
 * in them, and writes their copy to the store. A stream is a partition, named as positions name
 * it, such as "p7", and a node that owns it owns that partition of every topic. See
 * docs/cluster.md.
 */
interface Ownership {
    /**
     * The streams this node owns now, each with a number that changes whenever the node takes it
     * over again, or null if it owns every stream, as a node on its own does
     */
    fun owned(): Map<String, Long>?
}

/** Whether this node owns [stream] now */
fun Ownership.owns(stream: String): Boolean = owned()?.containsKey(stream) ?: true

/** A node on its own, which owns every stream */
object SoleOwner : Ownership {
    override fun owned(): Map<String, Long>? = null
}
