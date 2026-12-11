package io.dfox.commerce.infrastructure.messaging.kafka.payments

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getOrThrow
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.payments.PaymentAuthorized
import io.dfox.commerce.domain.payments.PaymentCaptured
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.PaymentFailed
import io.dfox.commerce.domain.payments.PaymentRefunded
import io.dfox.commerce.domain.payments.PaymentVoided
import io.dfox.commerce.infrastructure.avro.AvroCodec
import io.dfox.commerce.infrastructure.avro.PaymentWebhookAvro
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import io.dfox.commerce.infrastructure.avro.StoredMoneyAvro
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.kafka.AggregatesTopology
import io.dfox.commerce.infrastructure.messaging.kafka.CommandReply
import io.dfox.commerce.infrastructure.messaging.kafka.TYPE_HEADER
import io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules
import io.dfox.commerce.infrastructure.payments.fake.PaymentRecords
import kotlinx.coroutines.runBlocking
import org.apache.kafka.streams.StreamsBuilder
import org.apache.kafka.streams.processor.api.Processor
import org.apache.kafka.streams.processor.api.ProcessorContext
import org.apache.kafka.streams.processor.api.Record
import org.apache.kafka.streams.state.KeyValueBytesStoreSupplier
import org.apache.kafka.streams.state.KeyValueStore
import kotlin.time.Instant

/**
 * The fake payment processor's calls, on Kafka Streams. A call goes to the partition of what it's
 * about, keyed as its webhook will be, and the task that owns it answers it as
 * [FakeProcessorRules][io.dfox.commerce.infrastructure.payments.fake.FakeProcessorRules] says, from
 * the records in its store, one call at a time, so calls about the same payment take turns. A new
 * webhook goes to its topic, which is the processor's record, in the same transaction as the
 * records it changes and the answer, so a call is answered and recorded once.
 *
 * What the processor's reads need goes to the state topic, which every node reads: each answer,
 * each payment's capture, the authorizations still held for each payment, and each
 * authorization with what closed it.
 */
internal object PaymentCallsTopology {
    /** The name its commands and state topics are made from, which is the webhooks topic's */
    val name: String = TopicSpecs.paymentWebhooks.name

    /** The store where each task keeps its records */
    private fun recordsStore(name: String) = "$name-records"

    /**
     * Keys the answer to a call, in the state topic.
     *
     * @param idempotencyKey the call's idempotency key
     * @return the key of the webhook that answered it
     */
    fun answerOf(idempotencyKey: String): String = "answer/$idempotencyKey"

    /**
     * Keys a payment's capture, in the state topic.
     *
     * @param reference the payment's reference
     * @return the key of its capture's webhook
     */
    fun captureFor(reference: String): String = "capture-by-reference/$reference"

    /**
     * Finds the range of the authorizations still held for a payment, in the state topic.
     *
     * @param reference the payment's reference
     * @return the keys below and above their places
     */
    fun heldFor(reference: String): Pair<String, String> = "held/$reference/" to "held/$reference/￿"

    /**
     * Keys an authorization, in the state topic and a task's store.
     *
     * @param authorizationId the authorization's ID
     * @return the key of its webhook
     */
    fun authorizationOf(authorizationId: String): String = "authorization/$authorizationId"

    /**
     * Keys what closed an authorization, in the state topic and a task's store.
     *
     * @param authorizationId the authorization's ID
     * @return the key of its capture's or void's webhook
     */
    fun closingOf(authorizationId: String): String = "closing/$authorizationId"

    /** The latest webhook with [key], in a task's store */
    private fun latestOf(key: String) = "latest/$key"

    /** A capture, in a task's store */
    private fun captureOf(captureId: String) = "capture/$captureId"

    /** How much of a capture has been refunded, in a task's store */
    private fun refundedOf(captureId: String) = "refunded/$captureId"

    /**
     * Writes a webhook for the state topic or a store.
     *
     * @param webhook the webhook
     * @return its bytes, which carry their type
     */
    fun encode(webhook: PaymentEvent): ByteArray = AvroCodec.encodeValue(PaymentWebhookAvro.toAvro(webhook))

    /**
     * Reads a webhook that [encode] wrote.
     *
     * @param bytes its bytes
     * @return the webhook
     * @throws IllegalStateException if it can't be read, which is a bug, since only a task writes them
     */
    fun decode(bytes: ByteArray): PaymentEvent =
        AvroCodec.decodeValue(bytes)
            .andThen(PaymentWebhookAvro::fromAvro)
            .getOrThrow { error -> IllegalStateException("A payment's webhook can't be read: ${error.reason}") }

    /**
     * Adds the processor's calls to the aggregates' topology.
     *
     * @param builder the topology being built
     * @param prefix what every topic is named with
     * @param rules how the processor answers each call
     * @param clock the time, which a new webhook is made at
     * @param stores makes each store
     */
    fun add(builder: StreamsBuilder, prefix: String, rules: FakeProcessorRules, clock: () -> Instant, stores: (String) -> KeyValueBytesStoreSupplier): Unit =
        AggregatesTopology.addCommands(builder, prefix, name, stores = listOf(recordsStore(name)), storeOf = stores) { Answer(prefix, rules, clock) }

    /** Answers each call, saving the webhook it sends, if it's new, and replies with the answer */
    private class Answer(
        private val prefix: String,
        private val rules: FakeProcessorRules,
        private val clock: () -> Instant
    ) : Processor<String, ByteArray, String, ByteArray> {
        private lateinit var context: ProcessorContext<String, ByteArray>
        private lateinit var store: KeyValueStore<String, ByteArray>

        /** The task's records, as the rules read them. Reading the store never waits, so they're never suspended. */
        private val records = object : PaymentRecords {
            override suspend fun findAnswer(idempotencyKey: String) = webhook(answerOf(idempotencyKey))

            override suspend fun findLatest(key: String) = webhook(latestOf(key))

            override suspend fun findAuthorization(authorizationId: String) = webhook(authorizationOf(authorizationId)) as PaymentAuthorized?

            override suspend fun findClosing(authorizationId: String) = webhook(closingOf(authorizationId))

            override suspend fun findCapture(captureId: String) = webhook(captureOf(captureId)) as PaymentCaptured?

            override suspend fun findRefunded(captureId: String) = refunded(captureId)
        }

        override fun init(context: ProcessorContext<String, ByteArray>) {
            this.context = context
            store = context.getStateStore(recordsStore(name))
        }

        override fun process(record: Record<String, ByteArray>) {
            val call = RemoteAvro.decodeCall(record.value())
                .getOrThrow { error -> IllegalStateException("A call to the payment processor can't be read: ${error.reason}") }
            val webhook = runBlocking { rules.webhookFor(call, records, clock()) }
            if (webhook.isNew) {
                save(record, webhook.event)
            }
            val reply = CommandReply.Answered(FakeProcessorRules.Companion.answerOf(webhook.event))
            write(record, topic = AggregatesTopology.repliesTopic(prefix), key = AggregatesTopology.requestOf(record, name), value = reply.encoded().toByteArray())
        }

        /** Sends [webhook], and keeps what it changes in the task's store and the state topic */
        private fun save(record: Record<String, ByteArray>, webhook: PaymentEvent) {
            val avro = PaymentWebhookAvro.toAvro(webhook)
            write(record, topic = prefix + name, key = TopicSpecs.paymentWebhooks.key(webhook), value = AvroCodec.encode(avro), TYPE_HEADER to AvroCodec.typeOf(avro))
            val bytes = encode(webhook)
            keep(latestOf(TopicSpecs.paymentWebhooks.key(webhook)), bytes)
            keep(answerOf(webhook.idempotencyKey), bytes)
            when (webhook) {
                is PaymentAuthorized -> {
                    keep(authorizationOf(webhook.authorizationId), bytes)
                    share(record, authorizationOf(webhook.authorizationId), bytes)
                    share(record, heldFor(webhook.reference).first + webhook.authorizationId, bytes)
                }
                is PaymentCaptured -> {
                    close(record, webhook.authorizationId, bytes)
                    keep(captureOf(webhook.captureId), bytes)
                    share(record, captureFor(webhook.reference), bytes)
                }
                is PaymentVoided -> close(record, webhook.authorizationId, bytes)
                is PaymentRefunded -> {
                    val refunded = refunded(webhook.captureId)?.let { it + webhook.amount } ?: webhook.amount
                    keep(refundedOf(webhook.captureId), StoredMoneyAvro.encode(refunded))
                }
                is PaymentFailed -> Unit
            }
            // Last, since a call waits for its answer, and every node reads the state topic in order
            share(record, answerOf(webhook.idempotencyKey), bytes)
        }

        /** Records [closing] as what happened to the authorization, which is then no longer held for its payment */
        private fun close(record: Record<String, ByteArray>, authorizationId: String, closing: ByteArray) {
            val authorized = webhook(authorizationOf(authorizationId)) as PaymentAuthorized?
                ?: throw IllegalStateException("$authorizationId was closed before it was held")
            keep(closingOf(authorizationId), closing)
            share(record, closingOf(authorizationId), closing)
            share(record, heldFor(authorized.reference).first + authorizationId, null)
        }

        /** The webhook under [key] in the task's store, or null if there's none */
        private fun webhook(key: String): PaymentEvent? = store.get(key)?.let(::decode)

        /** How much of [captureId] has been refunded, or null if none has */
        private fun refunded(captureId: String): Money? =
            store.get(refundedOf(captureId))?.let { bytes ->
                StoredMoneyAvro.decode(bytes).getOrThrow { error -> IllegalStateException("$captureId's refunds can't be read: ${error.reason}") }
            }

        /** Keeps [value] under [key] in the task's store, for the calls that come after */
        private fun keep(key: String, value: ByteArray) = store.put(key, value)

        /** Writes [value] under [key] to the state topic, for every node's reads, or deletes it there if it's null */
        private fun share(record: Record<String, ByteArray>, key: String, value: ByteArray?) =
            write(record, topic = AggregatesTopology.stateTopic(prefix, name), key, value)

        /** Writes [value] under [key] to [topic], or deletes [key] there if it's null */
        private fun write(record: Record<String, ByteArray>, topic: String, key: String, value: ByteArray?, vararg headers: Pair<String, String>) =
            context.forward(AggregatesTopology.written(record, topic, key, value, *headers))
    }
}