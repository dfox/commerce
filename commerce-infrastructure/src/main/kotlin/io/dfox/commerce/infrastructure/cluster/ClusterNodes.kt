package io.dfox.commerce.infrastructure.cluster

import io.dfox.commerce.infrastructure.messaging.NodeReply
import io.dfox.commerce.infrastructure.messaging.Nodes
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlin.time.Duration.Companion.milliseconds

/**
 * The other nodes, found through [owners] and reached through [transport]. A stream with no owner
 * recorded, an owner that has lost it, or one that can't be reached, is asked about again a moment
 * later, since ownership is moving, for up to [ATTEMPTS] tries.
 */
class ClusterNodes(
    private val owners: StreamOwners,
    private val transport: NodeTransport
) : Nodes {

    override suspend fun send(stream: String, path: String, body: ByteArray): NodeReply {
        repeat(ATTEMPTS) {
            val owner = owners.ownerOf(stream)
            when (val answer = owner?.let { transport.post(it, path, body) }) {
                is NodeAnswer.Done -> return NodeReply.Done(answer.body)
                is NodeAnswer.Refused -> return NodeReply.Refused(answer.body)
                NodeAnswer.NotOwner, null -> owners.forget(stream)
            }
            delay(RETRY)
        }
        throw IllegalStateException("No node answered $path for $stream")
    }

    // One request for each stream, so a stream that has moved is asked of its new owner on its
    // own. An owner answers its streams' requests together, since its projection reads them all.
    override suspend fun sendToOwners(streams: Collection<String>, path: String) {
        coroutineScope {
            streams.map { stream ->
                async { val _ = send(stream, path, encodeStreams(listOf(stream))) }
            }.awaitAll()
        }
    }

    companion object {
        /**
         * About 20 seconds of tries, which is longer than a crashed node keeps its partitions, 10
         * seconds until its session runs out, and the rebalance that moves them
         */
        const val ATTEMPTS = 100

        private val RETRY = 200.milliseconds

        /** [streams] as a request's body, which [decodeStreams] reads */
        fun encodeStreams(streams: Collection<String>): ByteArray = streams.joinToString(",").toByteArray()

        fun decodeStreams(body: ByteArray): List<String> = String(body).split(",").filter { it.isNotEmpty() }
    }
}
