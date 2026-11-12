package io.dfox.commerce.infrastructure.cluster

/**
 * What this node answers other nodes, by path, such as "save/carts" for a cart that this node
 * owns. Each repository that another node may ask something of adds its own.
 */
class NodeRequests(handlers: List<Map<String, suspend (ByteArray) -> NodeAnswer>>) {

    private val byPath = handlers.flatMap { it.entries }.associate { it.key to it.value }

    /** The answer to [body] at [path], or null if this node has nothing at that path */
    suspend fun answer(path: String, body: ByteArray): NodeAnswer? = byPath[path]?.invoke(body)
}
