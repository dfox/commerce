package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.ReservationEvent
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.operations.deadletter.DeadLetterEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.CartAvro
import io.dfox.commerce.infrastructure.avro.CheckoutAvro
import io.dfox.commerce.infrastructure.avro.DeadLetterAvro
import io.dfox.commerce.infrastructure.avro.InventoryAvro
import io.dfox.commerce.infrastructure.avro.OperationAvro
import io.dfox.commerce.infrastructure.avro.OrderAvro
import io.dfox.commerce.infrastructure.avro.PaymentWebhookAvro
import io.dfox.commerce.infrastructure.avro.PaymentsAvro
import io.dfox.commerce.infrastructure.avro.AttributeAvro
import io.dfox.commerce.infrastructure.avro.ProductAvro
import io.dfox.commerce.infrastructure.avro.ReservationAvro
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.infrastructure.avro.StockAvro
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.Ownership
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.infrastructure.messaging.StreamClaims
import io.dfox.commerce.infrastructure.messaging.OperationRecord
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import org.apache.kafka.common.config.TopicConfig
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * Every topic, on Kafka. This is all the rest of the application sees of Kafka and Avro: each
 * property is an [EventLog] like any other, and [ownership] says which partitions of them this
 * node owns, each claimed in [claims], with a claim marker written to every topic.
 */
class KafkaTopics private constructor(private val connection: KafkaConnection, claims: StreamClaims) : AutoCloseable {

    private val logs = mutableListOf<KafkaEventLog<*>>()

    val sales: EventLog<SalesIntegrationEvent> = log(TopicSpecs.sales)
    val inventory: EventLog<InventoryIntegrationEvent> = log(TopicSpecs.inventory)
    val payments: EventLog<PaymentsIntegrationEvent> = log(TopicSpecs.payments)
    val carts: EventLog<CartEvent> = log(TopicSpecs.carts)
    val checkouts: EventLog<CheckoutEvent> = log(TopicSpecs.checkouts)
    val orders: EventLog<OrderEvent> = log(TopicSpecs.orders)
    val products: EventLog<ProductEvent> = log(TopicSpecs.products)
    val attributes: EventLog<AttributeEvent> = log(TopicSpecs.attributes)
    val stock: EventLog<InventoryEvent> = log(TopicSpecs.stock)
    val reservations: EventLog<ReservationEvent> = log(TopicSpecs.reservations)
    val paymentWebhooks: EventLog<PaymentEvent> = log(TopicSpecs.paymentWebhooks)
    val deadLetters: EventLog<DeadLetterEvent> = log(TopicSpecs.deadLetters)
    val operations: EventLog<OperationRecord> = log(TopicSpecs.operations)

    // Joins the group once every log is made, since a partition it's assigned is claimed in each
    private val kafkaOwnership = KafkaOwnership(connection, connection.topicName(KafkaConnection.OWNERSHIP), claims) { stream, epoch ->
        logs.forEach { it.claim(stream, epoch) }
    }

    val ownership: Ownership = kafkaOwnership

    private val kafkaSweeper = KafkaSweeper(connection, connection.topicName(KafkaConnection.SWEEPER))

    /** Whether this node is the one that sweeps and seeds */
    val sweeper: Sweeper = kafkaSweeper

    private fun <E : Any> log(spec: TopicSpec<E>): EventLog<E> =
        KafkaEventLog(spec, mappingOf(spec), connection).also { logs.add(it) }

    // Leaving the group first hands this node's partitions on before its connection closes
    override fun close() {
        kafkaSweeper.close()
        kafkaOwnership.close()
        logs.forEach { it.close() }
        connection.close()
    }

    companion object {
        // How each topic's events are written, by its name
        private val MAPPINGS: Map<String, AvroMapping<*>> = mapOf(
            TopicSpecs.sales.name to SalesAvro,
            TopicSpecs.inventory.name to InventoryAvro,
            TopicSpecs.payments.name to PaymentsAvro,
            TopicSpecs.carts.name to CartAvro,
            TopicSpecs.checkouts.name to CheckoutAvro,
            TopicSpecs.orders.name to OrderAvro,
            TopicSpecs.products.name to ProductAvro,
            TopicSpecs.attributes.name to AttributeAvro,
            TopicSpecs.stock.name to StockAvro,
            TopicSpecs.reservations.name to ReservationAvro,
            TopicSpecs.paymentWebhooks.name to PaymentWebhookAvro,
            TopicSpecs.deadLetters.name to DeadLetterAvro,
            TopicSpecs.operations.name to OperationAvro
        )

        /** How [spec]'s events are written, for one of the application's topics */
        @Suppress("UNCHECKED_CAST")
        internal fun <E : Any> mappingOf(spec: TopicSpec<E>): AvroMapping<E> =
            MAPPINGS[spec.name] as AvroMapping<E>? ?: throw IllegalArgumentException("${spec.name} isn't one of the application's topics")

        // Every refused request adds to it, so it keeps only the last week
        private val OPERATIONS_RETENTION = 7.days

        // The other topics are where the application's state is kept, so they keep every record
        private const val KEEP_FOREVER = "-1"

        /**
         * Connects to the broker in [config], makes any topic that's missing, and returns once this
         * node has joined the group that hands out the partitions, claiming each in [claims]. With
         * [reset], it first deletes every topic and consumer group under the config's prefix, for a
         * fresh start.
         *
         * @throws IllegalStateException if a topic has a different number of partitions from
         * [config]'s, such as one made before that changed, since its keys would be in other
         * partitions from where they belong now
         */
        fun open(config: KafkaConfig, reset: Boolean, claims: StreamClaims): KafkaTopics {
            val connection = KafkaConnection(config)
            if (reset) {
                connection.reset()
            }
            val retentions = ALL.associateWith { KEEP_FOREVER } +
                (TopicSpecs.operations to OPERATIONS_RETENTION.inWholeMilliseconds.toString())
            // A topic from an earlier run is kept as it is, so its retention is set again in case it changed
            retentions.forEach { (spec, retention) ->
                val topic = connection.topicName(spec.name)
                val configs = mapOf(TopicConfig.RETENTION_MS_CONFIG to retention)
                connection.createTopic(topic, configs)
                connection.configureTopic(topic, configs)
            }
            connection.createTopic(connection.topicName(KafkaConnection.OWNERSHIP))
            connection.createTopic(connection.topicName(KafkaConnection.SWEEPER), partitions = 1)
            (retentions.keys.map { connection.topicName(it.name) } + connection.topicName(KafkaConnection.OWNERSHIP)).forEach { topic ->
                val partitions = connection.partitionsOf(topic).size
                if (partitions != config.partitions) {
                    connection.close()
                    throw IllegalStateException(
                        "$topic has $partitions partitions, where every topic needs ${config.partitions}. " +
                            "Keys would be in other partitions from where they belong, so run ./reset.sh to start afresh."
                    )
                }
            }
            return KafkaTopics(connection, claims).also { topics ->
                topics.kafkaOwnership.awaitAssignment(ASSIGNMENT_WAIT)
                topics.kafkaSweeper.awaitAssignment(ASSIGNMENT_WAIT)
            }
        }

        // A rebalance takes a few seconds, and longer with nodes joining together
        private val ASSIGNMENT_WAIT = 60.seconds

        private val ALL = listOf(
            TopicSpecs.sales,
            TopicSpecs.inventory,
            TopicSpecs.payments,
            TopicSpecs.carts,
            TopicSpecs.checkouts,
            TopicSpecs.orders,
            TopicSpecs.products,
            TopicSpecs.attributes,
            TopicSpecs.stock,
            TopicSpecs.reservations,
            TopicSpecs.paymentWebhooks,
            TopicSpecs.deadLetters
        )
    }
}
