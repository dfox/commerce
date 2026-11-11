package io.dfox.commerce.infrastructure.messaging

/**
 * The other nodes of a cluster, which a request about an entity is sent to when another node owns
 * its stream. Only the owner saves an entity, so a save, a change to a product's stock or a call to
 * the payment processor goes to the node that owns it, and comes back with its answer. See
 * docs/cluster.md.
 */
interface Nodes {
    /**
     * Sends [body] to [path] on the node that owns [stream], and returns its reply. If ownership is
     * moving, it asks again, as the stream's new owner takes it over.
     *
     * @throws IllegalStateException if no node would answer for [stream], such as while every
     * node that could own it is down
     */
    suspend fun send(stream: String, path: String, body: ByteArray): NodeReply

    /**
     * Sends a request to [path] once on each node that owns any of [streams], such as to catch up
     * its copies of them. Each is sent the streams it's asked about, so that one that has lost any
     * of them can say so, and the request is asked of their new owner.
     */
    suspend fun sendToOwners(streams: Collection<String>, path: String)
}

/** What a node answered a request about an entity it owns */
sealed interface NodeReply {
    /** It did what was asked, and [body] says what came of it, if anything */
    class Done(val body: ByteArray) : NodeReply

    /** It refused, as an error that [body] holds, such as a version conflict */
    class Refused(val body: ByteArray) : NodeReply
}
