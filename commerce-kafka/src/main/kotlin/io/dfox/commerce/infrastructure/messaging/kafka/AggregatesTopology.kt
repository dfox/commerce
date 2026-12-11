package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrThrow
import com.github.michaelbull.result.mapBoth
import io.dfox.commerce.infrastructure.avro.AvroCodec
import org.apache.avro.specific.SpecificRecord
import org.apache.kafka.common.header.internals.RecordHeaders
import org.apache.kafka.common.serialization.Serdes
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
import org.apache.kafka.streams.state.KeyValueBytesStoreSupplier
import org.apache.kafka.streams.state.KeyValueStore
import org.apache.kafka.streams.state.Stores

/**
 * The aggregates whose saves go through Kafka Streams. A save sends the event it proposes to its
 * aggregate's commands topic, and [Decide] checks it against the aggregate as its store holds it,
 * one command at a time for each partition, which is all the locking a save needs. One that takes
 * commands rather than events, as [CommandSpec] says, has [Handle] run each command instead. An
 * event that follows on is written to the aggregate's topic, which is still the record of truth,
 * with the aggregate after it to a state topic and the reply to the replies topic. Streams commits
 * all of that, the store and its place among the commands in one transaction, so nothing is half
 * saved, and a node that lost a partition can't save to it, since its transaction is fenced off.
 *
 * Every node reads each state topic into a global table, keyed as [StateKeys] says, so any node
 * answers a read from its own copy.
 */
internal object AggregatesTopology {
    /** The header naming the request a command answers, which its reply is keyed by */
    const val REQUEST_HEADER = "commerce.request"

    /** The header naming the topic each record the processor writes goes to */
    private const val TARGET_HEADER = "commerce.target"

    /** The headers saying what work a command is for, which everything it writes carries on */
    private val WORK_HEADERS = listOf(CORRELATION_ID_HEADER, ACTOR_HEADER, VIA_HEADER)

    /**
     * Names an aggregate's commands topic.
     *
     * @param prefix what every topic is named with
     * @param name the aggregate's name
     * @return the topic's name
     */
    fun commandsTopic(prefix: String, name: String): String = "$prefix$name-commands"

    /**
     * Names an aggregate's state topic.
     *
     * @param prefix what every topic is named with
     * @param name the aggregate's name
     * @return the topic's name
     */
    fun stateTopic(prefix: String, name: String): String = "$prefix$name-state"

    /**
     * Names the topic every command's reply goes to.
     *
     * @param prefix what every topic is named with
     * @return the topic's name
     */
    fun repliesTopic(prefix: String): String = "${prefix}replies"

    /**
     * Names the global table where every node reads an aggregate's state topic.
     *
     * @param name the aggregate's name
     * @return the table's store's name
     */
    fun stateStore(name: String): String = "$name-state"

    /** The store where the task that owns a partition keeps [name]'s aggregates, unique keys, notes and counts */
    private fun aggregatesStore(name: String) = "$name-aggregates"

    /**
     * Builds the topology.
     *
     * @param prefix what every topic is named with
     * @param specs the aggregates saved as events a service proposes
     * @param commands the aggregates that take commands
     * @param stores makes each store, on disk, as a node keeps them, unless a test says otherwise
     * @param also adds anything else to the topology, such as the payment processor's calls
     * @return the topology
     */
    fun build(
        prefix: String,
        specs: List<AggregateSpec<*, *>>,
        commands: List<CommandSpec<*, *, *>>,
        stores: (String) -> KeyValueBytesStoreSupplier = Stores::persistentKeyValueStore,
        also: (StreamsBuilder, (String) -> KeyValueBytesStoreSupplier) -> Unit = { _, _ -> }
    ): Topology {
        val builder = StreamsBuilder()
        specs.forEach { spec -> add(builder, prefix, spec, stores) { Decide(spec, prefix) } }
        commands.forEach { command -> add(builder, prefix, command.aggregate, stores) { Handle(command, prefix) } }
        also(builder, stores)
        return builder.build()
    }

    /**
     * Adds what takes an aggregate's commands: its processor, which takes them one at a time for each
     * partition and sends what it writes to the topic each record names, as [written] says, and the
     * global table on every node of its state topic.
     *
     * @param builder the topology being built
     * @param prefix what every topic is named with
     * @param name the aggregate's name
     * @param stores the stores the processor uses
     * @param storeOf makes each store
     * @param processor makes the processor, once for each task
     */
    fun addCommands(
        builder: StreamsBuilder,
        prefix: String,
        name: String,
        stores: List<String>,
        storeOf: (String) -> KeyValueBytesStoreSupplier,
        processor: () -> Processor<String, ByteArray, String, ByteArray>
    ) {
        stores.forEach { store ->
            builder.addStateStore(Stores.keyValueStoreBuilder(storeOf(store), Serdes.String(), Serdes.ByteArray()))
        }
        builder.stream(commandsTopic(prefix, name), Consumed.with(Serdes.String(), Serdes.ByteArray()))
            .process(ProcessorSupplier { processor() }, *stores.toTypedArray())
            .to(
                TopicNameExtractor { _, _, context -> String(context.headers().lastHeader(TARGET_HEADER).value()) },
                Produced.with(Serdes.String(), Serdes.ByteArray())
            )
        val _ = builder.globalTable(
            stateTopic(prefix, name),
            Consumed.with(Serdes.String(), Serdes.ByteArray()),
            Materialized.`as`<String, ByteArray>(storeOf(stateStore(name)))
        )
    }

    /**
     * Makes a record for a processor to write, at the time of the command it follows from, and with
     * the same correlation ID, actor and via, so that everything a request caused can be found by
     * it, and says who it was for.
     *
     * @param command the command the record follows from
     * @param topic the topic it goes to
     * @param key its key
     * @param value its value, or null to delete [key] there
     * @param headers any other headers, such as its type
     * @return the record
     */
    fun written(command: Record<String, ByteArray>, topic: String, key: String, value: ByteArray?, vararg headers: Pair<String, String>): Record<String, ByteArray> {
        val written = RecordHeaders().add(TARGET_HEADER, topic.toByteArray())
        headers.forEach { (name, header) -> val _ = written.add(name, header.toByteArray()) }
        WORK_HEADERS.forEach { work -> command.headers().lastHeader(work)?.let { header -> val _ = written.add(header) } }
        return Record(key, value, command.timestamp(), written)
    }

    /**
     * Finds the request a command asks for a reply to.
     *
     * @param command the command
     * @param name the aggregate's name, for the error
     * @return the request
     * @throws IllegalStateException if it names none, which is a bug
     */
    fun requestOf(command: Record<String, ByteArray>, name: String): String =
        command.headers().lastHeader(REQUEST_HEADER)?.value()?.let { String(it) }
            ?: throw IllegalStateException("A command to $name has no request to reply to")

    /** Adds what takes [spec]'s commands, with its one store */
    private fun add(
        builder: StreamsBuilder,
        prefix: String,
        spec: AggregateSpec<*, *>,
        storeOf: (String) -> KeyValueBytesStoreSupplier,
        processor: () -> Processor<String, ByteArray, String, ByteArray>
    ) = addCommands(builder, prefix, name = spec.name, stores = listOf(aggregatesStore(spec.name)), storeOf, processor)

    /**
     * Checks each event a save proposes against its aggregate, saves the ones that follow on, and
     * replies to every one
     */
    private class Decide<E : Any, S : Any>(spec: AggregateSpec<E, S>, prefix: String) : Saving<E, S>(spec, prefix) {
        override fun process(record: Record<String, ByteArray>) {
            val type = typeIn(record.headers()) ?: throw IllegalStateException("A command to ${spec.name} has no type")
            val event = AvroCodec.decode(type, record.value())
                .andThen(spec.events::fromAvro)
                .getOrThrow { error -> IllegalStateException("A command to ${spec.name} can't be read: ${error.reason}") }
            val key = spec.keyOf(event)
            val current = current(key)
            val taken = spec.uniqueKeysOf(event).firstOrNull { unique -> aggregates.get(StateKeys.uniqueOf(unique)) != null }
            val removed = aggregates.get(StateKeys.removedOf(key)) != null
            val reply = when {
                spec.creates(event) && current != null -> CommandReply.AlreadyExists
                spec.creates(event) && removed -> CommandReply.Removed
                spec.creates(event) && taken != null -> CommandReply.Duplicate(taken)
                current == null && !spec.creates(event) -> CommandReply.NotFound
                current != null && spec.versionOf(current) != spec.sequenceNumberOf(event) - 1 ->
                    CommandReply.Conflict(spec.versionOf(current))
                else -> applied(record, key, event, current, CommandReply.Accepted)
            }
            reply(record, reply)
        }
    }

    /**
     * Runs each command on its aggregate as the store holds it, one at a time for each partition,
     * saves the event it makes, if any, and replies to every one
     */
    private class Handle<C : Any, E : Any, S : Any>(
        private val command: CommandSpec<C, E, S>,
        prefix: String
    ) : Saving<E, S>(command.aggregate, prefix) {
        override fun process(record: Record<String, ByteArray>) {
            val handled = command.decode(record.value())
            val key = command.keyOf(handled)
            val current = current(key)
            val reply = command.decide(current, handled).mapBoth(
                success = { event ->
                    event?.let { applied(record, key, it, current, CommandReply.Handled(spec.sequenceNumberOf(it))) }
                        ?: CommandReply.Handled(null)
                },
                failure = { error -> CommandReply.Rejected(error) }
            )
            reply(record, reply)
        }
    }

    /**
     * What both kinds of processor do to save an event and reply, in the transaction Streams commits
     * for the command
     */
    private abstract class Saving<E : Any, S : Any>(
        protected val spec: AggregateSpec<E, S>,
        private val prefix: String
    ) : Processor<String, ByteArray, String, ByteArray> {
        private lateinit var context: ProcessorContext<String, ByteArray>
        protected lateinit var aggregates: KeyValueStore<String, ByteArray>

        /** What this task holds, for a check that spans aggregates */
        private val held = object : TaskState<S> {
            override fun aggregate(key: String): S? = current(key)

            override fun note(name: String): String? = aggregates.get(StateKeys.noteOf(name))?.let { String(it) }
        }

        override fun init(context: ProcessorContext<String, ByteArray>) {
            this.context = context
            aggregates = context.getStateStore(aggregatesStore(spec.name))
        }

        /**
         * Finds an aggregate as this task holds it.
         *
         * @param key the aggregate's key
         * @return the aggregate, or null if there's none
         */
        protected fun current(key: String): S? =
            aggregates.get(key)?.let { bytes ->
                spec.state.decode(bytes).getOrThrow { error -> IllegalStateException("$key can't be read: ${error.reason}") }
            }

        /**
         * Writes a reply to the replies topic, keyed by the request the command answers.
         *
         * @param record the command
         * @param reply the reply
         */
        protected fun reply(record: Record<String, ByteArray>, reply: CommandReply): Unit =
            write(record, topic = repliesTopic(prefix), key = requestOf(record, spec.name), value = reply.encoded().toByteArray())

        /**
         * Saves an event, unless the domain refuses it, from what the task holds, or the aggregate
         * does. The aggregate refusing it is a bug, but it's replied to rather than thrown, since a
         * throw here would stop the whole topology, every aggregate's saves with it.
         *
         * @param record the command
         * @param key the aggregate's key
         * @param event the event
         * @param current the aggregate as the task holds it, or null if there's none
         * @param saved the reply if it's saved
         * @return [saved], or why it was refused
         */
        protected fun applied(record: Record<String, ByteArray>, key: String, event: E, current: S?, saved: CommandReply): CommandReply {
            val refusal = spec.refusalOf(event, held)
            if (refusal != null) {
                return CommandReply.Rejected(refusal)
            }
            val after = try {
                spec.apply(current, event)
            } catch (e: IllegalStateException) {
                return CommandReply.Refused(e.message ?: e.toString())
            } catch (e: IllegalArgumentException) {
                return CommandReply.Refused(e.message ?: e.toString())
            }
            spec.uniqueKeysOf(event).forEach { unique -> aggregates.put(StateKeys.uniqueOf(unique), key.toByteArray()) }
            spec.notesOf(event).forEach { (name, value) -> aggregates.put(StateKeys.noteOf(name), value.toByteArray()) }
            val avro = spec.events.toAvro(event)
            if (after == null) {
                remove(record, key, avro, event, checkNotNull(current) { "$key was removed before it was made" })
            }
            else {
                save(record, key, avro, event, current, after)
            }
            spec.publications.forEach { publication -> publish(record, publication, event) }
            return saved
        }

        /** Writes what other contexts hear of [event], if anything, in the same transaction as the event */
        private fun <I : Any> publish(record: Record<String, ByteArray>, publication: Publication<E, I>, event: E) {
            val told = publication.translate(event) ?: return
            val avro = publication.mapping.toAvro(told)
            write(record, topic = prefix + publication.topic, key = publication.keyOf(told), value = AvroCodec.encode(avro), TYPE_HEADER to AvroCodec.typeOf(avro))
        }

        /**
         * Writes the event to its topic, and takes the aggregate, its places in its lists and its
         * history out of the state topic, keeping only that its ID was used
         */
        private fun remove(record: Record<String, ByteArray>, key: String, avro: SpecificRecord, event: E, before: S) {
            aggregates.delete(key)
            aggregates.put(StateKeys.removedOf(key), spec.sequenceNumberOf(event).toString().toByteArray())
            write(record, topic = prefix + spec.name, key, value = AvroCodec.encode(avro), TYPE_HEADER to AvroCodec.typeOf(avro))
            val stateTopic = stateTopic(prefix, spec.name)
            count(record, before, null)
            write(record, topic = stateTopic, key = StateKeys.aggregateOf(key), value = null)
            spec.indexesOf(before).forEach { place -> write(record, topic = stateTopic, key = StateKeys.indexOf(place), value = null) }
            if (spec.keepsHistory) {
                (0..spec.versionOf(before)).forEach { sequenceNumber ->
                    write(record, topic = stateTopic, key = StateKeys.versionOf(key, sequenceNumber), value = null)
                    write(record, topic = stateTopic, key = StateKeys.eventOf(key, sequenceNumber), value = null)
                }
            }
        }

        /**
         * Writes the event to its topic, and the aggregate after it, with its places in its lists, to the
         * state topic
         */
        private fun save(record: Record<String, ByteArray>, key: String, avro: SpecificRecord, event: E, before: S?, after: S) {
            val state = spec.state.encode(after)
            aggregates.put(key, state)
            write(record, topic = prefix + spec.name, key, value = AvroCodec.encode(avro), TYPE_HEADER to AvroCodec.typeOf(avro))
            val stateTopic = stateTopic(prefix, spec.name)
            count(record, before, after)
            write(record, topic = stateTopic, key = StateKeys.aggregateOf(key), value = state)
            if (spec.keepsHistory) {
                val sequenceNumber = spec.sequenceNumberOf(event)
                write(record, topic = stateTopic, key = StateKeys.versionOf(key, sequenceNumber), value = state)
                write(record, topic = stateTopic, key = StateKeys.eventOf(key, sequenceNumber), value = AvroCodec.encodeValue(avro))
            }
            val places = spec.indexesOf(after)
            before?.let(spec.indexesOf).orEmpty().filterNot { it in places }.forEach { place ->
                write(record, topic = stateTopic, key = StateKeys.indexOf(place), value = null)
            }
            places.forEach { place -> write(record, topic = stateTopic, key = StateKeys.indexOf(place), value = key.toByteArray()) }
        }

        /**
         * Moves the aggregate from the counts [before] is in to those [after] is in, writing each count
         * that changed
         */
        private fun count(record: Record<String, ByteArray>, before: S?, after: S?) {
            val left = before?.let(spec.countsOf).orEmpty().groupingBy { it }.eachCount()
            val joined = after?.let(spec.countsOf).orEmpty().groupingBy { it }.eachCount()
            (left.keys + joined.keys).forEach { name ->
                val change = (joined[name] ?: 0) - (left[name] ?: 0)
                if (change != 0) {
                    val key = StateKeys.countOf(name)
                    val counted = (aggregates.get(key)?.let { String(it).toInt() } ?: 0) + change
                    val value = counted.takeIf { it > 0 }?.toString()?.toByteArray()
                    if (value == null) aggregates.delete(key) else aggregates.put(key, value)
                    write(record, topic = stateTopic(prefix, spec.name), key, value)
                }
            }
        }

        /** Writes [value] under [key] to [topic], or deletes [key] there if it's null */
        private fun write(record: Record<String, ByteArray>, topic: String, key: String, value: ByteArray?, vararg headers: Pair<String, String>) =
            context.forward(written(record, topic, key, value, *headers))
    }
}
