package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.infrastructure.avro.AvroCodec
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.Serdes
import org.apache.kafka.common.utils.Bytes
import org.apache.kafka.streams.StreamsBuilder
import org.apache.kafka.streams.Topology
import org.apache.kafka.streams.kstream.Consumed
import org.apache.kafka.streams.kstream.Materialized
import org.apache.kafka.streams.kstream.Produced
import org.apache.kafka.streams.processor.TopicNameExtractor
import org.apache.kafka.streams.processor.api.Processor
import org.apache.kafka.streams.processor.api.ProcessorContext
import org.apache.kafka.streams.processor.api.ProcessorSupplier
import org.apache.kafka.streams.processor.api.Record
import org.apache.kafka.streams.state.KeyValueStore
import org.apache.kafka.streams.state.Stores

/**
 * The aggregates whose saves go through Kafka Streams. A save sends the event it proposes to its
 * aggregate's commands topic, and [Decide] checks it against the aggregate as its store holds it,
 * one command at a time for each partition, which is all the locking a save needs. A command that
 * follows on is written to the aggregate's topic, which is still the record of truth, with the
 * aggregate after it to a state topic and the reply to the replies topic. Streams commits all of
 * that, the store and its place among the commands in one transaction, so nothing is half saved,
 * and a node that lost a partition can't save to it, since its transaction is fenced off.
 *
 * Every node reads each state topic into a global table, keyed as [StateKeys] says, so any node
 * answers a read from its own copy.
 */
internal object AggregatesTopology {
    // The request a command answers, which its reply is keyed by
    const val REQUEST_HEADER = "commerce.request"

    // The topic each record the processor writes goes to
    private const val TARGET_HEADER = "commerce.target"

    fun commandsTopic(prefix: String, name: String) = "$prefix$name-commands"

    fun stateTopic(prefix: String, name: String) = "$prefix$name-state"

    fun repliesTopic(prefix: String) = "${prefix}replies"

    /** Where every node reads [name]'s aggregates and lists */
    fun stateStore(name: String) = "$name-state"

    private fun aggregatesStore(name: String) = "$name-aggregates"

    fun build(prefix: String, specs: List<AggregateSpec<*, *>>): Topology {
        val builder = StreamsBuilder()
        specs.forEach { spec -> add(builder, prefix, spec) }
        return builder.build()
    }

    private fun <E : Any, S : Any> add(builder: StreamsBuilder, prefix: String, spec: AggregateSpec<E, S>) {
        builder.addStateStore(
            Stores.keyValueStoreBuilder(Stores.persistentKeyValueStore(aggregatesStore(spec.name)), Serdes.String(), Serdes.ByteArray())
        )
        builder.stream(commandsTopic(prefix, spec.name), Consumed.with(Serdes.String(), Serdes.ByteArray()))
            .process(ProcessorSupplier { Decide(spec, prefix) }, aggregatesStore(spec.name))
            .to(
                TopicNameExtractor { _, _, context -> String(context.headers().lastHeader(TARGET_HEADER).value()) },
                Produced.with(Serdes.String(), Serdes.ByteArray())
            )
        val _ = builder.globalTable(
            stateTopic(prefix, spec.name),
            Consumed.with(Serdes.String(), Serdes.ByteArray()),
            Materialized.`as`<String, ByteArray, KeyValueStore<Bytes, ByteArray>>(stateStore(spec.name))
        )
    }

    /** Checks each command against its aggregate, saves the ones that follow on, and replies to every one */
    private class Decide<E : Any, S : Any>(
        private val spec: AggregateSpec<E, S>,
        private val prefix: String
    ) : Processor<String, ByteArray, String, ByteArray> {
        private lateinit var context: ProcessorContext<String, ByteArray>
        private lateinit var aggregates: KeyValueStore<String, ByteArray>

        override fun init(context: ProcessorContext<String, ByteArray>) {
            this.context = context
            aggregates = context.getStateStore(aggregatesStore(spec.name))
        }

        override fun process(record: Record<String, ByteArray>) {
            val request = record.headers().lastHeader(REQUEST_HEADER)?.value()?.let { String(it) }
                ?: throw IllegalStateException("A command to ${spec.name} has no request to reply to")
            val type = typeIn(record.headers()) ?: throw IllegalStateException("A command to ${spec.name} has no type")
            val event = AvroCodec.decode(type, record.value())
                .andThen(spec.events::fromAvro)
                .getOrElse { error -> throw IllegalStateException("A command to ${spec.name} can't be read: ${error.reason}") }
            val key = spec.keyOf(event)
            val current = aggregates.get(key)?.let { bytes ->
                spec.state.decode(bytes).getOrElse { error -> throw IllegalStateException("$key can't be read: ${error.reason}") }
            }
            val taken = spec.uniqueKeysOf(event).firstOrNull { unique -> aggregates.get(StateKeys.uniqueOf(unique)) != null }
            val removed = aggregates.get(StateKeys.removedOf(key)) != null
            val reply = when {
                spec.creates(event) && (current != null || removed) -> CommandReply.AlreadyExists
                spec.creates(event) && taken != null -> CommandReply.Duplicate(taken)
                current == null && !spec.creates(event) -> CommandReply.NotFound
                current != null && spec.versionOf(current) != spec.sequenceNumberOf(event) - 1 ->
                    CommandReply.Conflict(spec.versionOf(current))
                else -> applied(record, key, type, event, current)
            }
            write(record, repliesTopic(prefix), request, reply.encoded().toByteArray())
        }

        /**
         * Saves [event], unless the aggregate refuses it. A refusal is a bug, but it's replied to
         * rather than thrown, since a throw here would stop the whole topology, every aggregate's
         * saves with it.
         */
        private fun applied(record: Record<String, ByteArray>, key: String, type: String, event: E, current: S?): CommandReply {
            val after = try {
                spec.apply(current, event)
            } catch (e: IllegalStateException) {
                return CommandReply.Refused(e.message ?: e.toString())
            } catch (e: IllegalArgumentException) {
                return CommandReply.Refused(e.message ?: e.toString())
            }
            spec.uniqueKeysOf(event).forEach { unique -> aggregates.put(StateKeys.uniqueOf(unique), key.toByteArray()) }
            if (after == null) {
                remove(record, key, type, event, checkNotNull(current) { "$key was removed before it was made" })
            }
            else {
                save(record, key, type, event, current, after)
            }
            spec.publications.forEach { publication -> publish(record, publication, event) }
            return CommandReply.Accepted
        }

        /** Writes what other contexts hear of [event], if anything, in the same transaction as the event */
        private fun <I : Any> publish(record: Record<String, ByteArray>, publication: Publication<E, I>, event: E) {
            val told = publication.translate(event) ?: return
            val avro = publication.mapping.toAvro(told)
            write(record, prefix + publication.topic, publication.keyOf(told), AvroCodec.encode(avro), TYPE_HEADER to AvroCodec.typeOf(avro))
        }

        /**
         * Writes the event to its topic, and takes the aggregate, its places in its lists and its
         * history out of the state topic, keeping only that its ID was used
         */
        private fun remove(record: Record<String, ByteArray>, key: String, type: String, event: E, before: S) {
            aggregates.delete(key)
            aggregates.put(StateKeys.removedOf(key), spec.sequenceNumberOf(event).toString().toByteArray())
            write(record, prefix + spec.name, key, record.value(), TYPE_HEADER to type)
            val stateTopic = stateTopic(prefix, spec.name)
            write(record, stateTopic, StateKeys.aggregateOf(key), null)
            spec.indexesOf(before).forEach { place -> write(record, stateTopic, StateKeys.indexOf(place), null) }
            if (spec.keepsHistory) {
                (0..spec.versionOf(before)).forEach { sequenceNumber ->
                    write(record, stateTopic, StateKeys.versionOf(key, sequenceNumber), null)
                    write(record, stateTopic, StateKeys.eventOf(key, sequenceNumber), null)
                }
            }
        }

        /** Writes the event to its topic, and the aggregate after it, with its places in its lists, to the state topic */
        private fun save(record: Record<String, ByteArray>, key: String, type: String, event: E, before: S?, after: S) {
            val state = spec.state.encode(after)
            aggregates.put(key, state)
            write(record, prefix + spec.name, key, record.value(), TYPE_HEADER to type)
            val stateTopic = stateTopic(prefix, spec.name)
            write(record, stateTopic, StateKeys.aggregateOf(key), state)
            if (spec.keepsHistory) {
                val sequenceNumber = spec.sequenceNumberOf(event)
                write(record, stateTopic, StateKeys.versionOf(key, sequenceNumber), state)
                write(record, stateTopic, StateKeys.eventOf(key, sequenceNumber), AvroCodec.encodeValue(spec.events.toAvro(event)))
            }
            val places = spec.indexesOf(after)
            before?.let(spec.indexesOf).orEmpty().filterNot { it in places }.forEach { place ->
                write(record, stateTopic, StateKeys.indexOf(place), null)
            }
            places.forEach { place -> write(record, stateTopic, StateKeys.indexOf(place), key.toByteArray()) }
        }

        /** Writes [value] under [key] to [topic], or deletes [key] there if it's null */
        private fun write(record: Record<String, ByteArray>, topic: String, key: String, value: ByteArray?, vararg headers: Pair<String, String>) {
            val written = RecordHeaders().add(TARGET_HEADER, topic.toByteArray())
            headers.forEach { (name, header) -> val _ = written.add(name, header.toByteArray()) }
            context.forward(Record(key, value, record.timestamp(), written))
        }
    }
}
