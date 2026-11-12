package io.dfox.commerce.infrastructure.cluster

/** How one node reaches another, such as over HTTP, and what came back */
interface NodeTransport {
    /**
     * [body] sent to [path] on the node at [address], and its answer, or null if it couldn't be
     * reached, which means it never got the request, so asking again can't do anything twice
     *
     * @throws IllegalStateException if the request may have reached the node but its answer didn't
     * come back, such as after a timeout, since it may have been done, and not every request is
     * safe to do twice
     */
    suspend fun post(address: String, path: String, body: ByteArray): NodeAnswer?
}
