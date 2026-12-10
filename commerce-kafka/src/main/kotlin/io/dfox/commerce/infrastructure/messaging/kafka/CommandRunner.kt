package io.dfox.commerce.infrastructure.messaging.kafka

import kotlinx.coroutines.CoroutineScope
import org.apache.kafka.streams.state.ReadOnlyKeyValueStore

/**
 * Where [StreamsAggregates]' topology runs: on Kafka Streams, as [KafkaCommandRunner] runs it on
 * every node, or in a test, which runs it in-process. Either way it sends each command to the
 * topology and hands back the reply, and gives this node's copy of each state topic.
 */
internal interface CommandRunner : AutoCloseable {
    /**
     * Starts running the topology, and returns once commands can be answered.
     *
     * @param scope the scope it runs in
     */
    suspend fun start(scope: CoroutineScope)

    /**
     * Sends a command and waits for its reply.
     *
     * @param name the aggregate's name, such as "carts"
     * @param key the aggregate's key
     * @param value the command
     * @param headers the record's headers, such as its correlation ID
     * @return the reply
     * @throws IllegalStateException if no reply comes in time
     */
    suspend fun send(name: String, key: String, value: ByteArray, headers: List<Pair<String, String>>): CommandReply

    /**
     * Gives this node's copy of an aggregate's state topic.
     *
     * @param name the aggregate's name
     * @return the copy, keyed as [StateKeys] says
     */
    fun stateOf(name: String): ReadOnlyKeyValueStore<String, ByteArray>
}
