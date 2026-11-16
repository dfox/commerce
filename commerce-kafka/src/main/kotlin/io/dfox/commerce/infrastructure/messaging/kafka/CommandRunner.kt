package io.dfox.commerce.infrastructure.messaging.kafka

import kotlinx.coroutines.CoroutineScope
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore

/**
 * Where [StreamsAggregates]' topology runs: on Kafka Streams, as [KafkaCommandRunner] runs it on
 * every node, or in a test, which runs it in-process. Either way it sends each command to the
 * topology and hands back the reply, and gives this node's copy of each state topic.
 */
internal interface CommandRunner : AutoCloseable {
    /** Starts running the topology, in [scope], and returns once commands can be answered */
    suspend fun start(scope: CoroutineScope)

    /** Sends [value] to the commands of what's [name]d, keyed by [key], with [headers], and waits for its reply */
    suspend fun send(name: String, key: String, value: ByteArray, headers: List<Pair<String, String>>): CommandReply

    /** This node's copy of what's [name]d's state topic */
    fun stateOf(name: String): ReadOnlyKeyValueStore<String, ByteArray>
}
