package io.dfox.commerce.infrastructure.messaging.kafka

import io.micrometer.core.instrument.simple.SimpleMeterRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.apache.kafka.common.serialization.Serdes
import org.apache.kafka.streams.StreamsBuilder
import org.apache.kafka.streams.Topology
import org.apache.kafka.streams.kstream.Consumed
import org.apache.kafka.streams.kstream.Produced
import org.apache.kafka.streams.processor.api.Processor
import org.apache.kafka.streams.processor.api.ProcessorContext
import org.apache.kafka.streams.processor.api.ProcessorSupplier
import org.apache.kafka.streams.processor.api.Record
import kotlin.io.path.createTempDirectory
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

class KafkaCommandRunnerTest {

    private val config = KafkaTestServer.config()

    private val commands = AggregatesTopology.commandsTopic(config.prefix, "carts")

    /** Runs [block] with a runner of [topology], whose commands wait [waitLimit] for their replies */
    private fun withRunner(topology: Topology, waitLimit: Duration, block: suspend (KafkaCommandRunner) -> Unit) = runBlocking {
        val runner = KafkaCommandRunner(
            config,
            stateDirectory = createTempDirectory("command-runner-test"),
            waitLimit = waitLimit,
            topology = topology,
            names = listOf("carts"),
            meters = SimpleMeterRegistry()
        )
        val scope = CoroutineScope(Dispatchers.Default)
        try {
            runner.start(scope)
            block(runner)
        } finally {
            runner.close()
            scope.cancel()
        }
    }

    @Test
    fun `a command whose reply doesn't come in time throws rather than cancelling its caller`() {
        // Reads the commands and never replies
        val builder = StreamsBuilder()
        builder.stream(commands, Consumed.with(Serdes.String(), Serdes.ByteArray())).foreach { _, _ -> }

        withRunner(builder.build(), waitLimit = 1.seconds) { runner ->
            val error = assertFailsWith<IllegalStateException> {
                runner.send("carts", key = "cart-1", value = ByteArray(0), headers = emptyList())
            }

            assertEquals("No reply to a command for carts cart-1 within 1s", error.message)
        }
    }

    @Test
    fun `a reply that can't be read fails its command, and the replies after it still arrive`() {
        // Answers every command with a reply nobody can read
        val builder = StreamsBuilder()
        builder.stream(commands, Consumed.with(Serdes.String(), Serdes.ByteArray()))
            .process(ProcessorSupplier { Unreadable() })
            .to(AggregatesTopology.repliesTopic(config.prefix), Produced.with(Serdes.String(), Serdes.ByteArray()))

        withRunner(builder.build(), waitLimit = 30.seconds) { runner ->
            repeat(2) { attempt ->
                val error = assertFailsWith<IllegalStateException>("attempt $attempt") {
                    runner.send("carts", key = "cart-1", value = ByteArray(0), headers = emptyList())
                }

                assertEquals("The reply to a command can't be read: Unreadable reply to a command: unreadable", error.message)
            }
        }
    }

    /** Replies to each command, by its request, with text that isn't a reply */
    private class Unreadable : Processor<String, ByteArray, String, ByteArray> {
        private lateinit var context: ProcessorContext<String, ByteArray>

        override fun init(context: ProcessorContext<String, ByteArray>) {
            this.context = context
        }

        override fun process(record: Record<String, ByteArray>) {
            val request = String(record.headers().lastHeader(AggregatesTopology.REQUEST_HEADER).value())
            context.forward(Record(request, "unreadable".toByteArray(), record.timestamp()))
        }
    }
}
