package io.dfox.commerce.infrastructure.cluster

/** How one node reaches another, such as over HTTP, and what came back */
interface NodeTransport {
    /** [body] sent to [path] on the node at [address], and its answer, or null if it couldn't be reached */
    suspend fun post(address: String, path: String, body: ByteArray): NodeAnswer?
}
