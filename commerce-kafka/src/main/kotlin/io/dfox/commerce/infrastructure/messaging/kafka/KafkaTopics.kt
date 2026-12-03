package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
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
import io.dfox.commerce.domain.sales.shopper.ShopperEvent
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
import io.dfox.commerce.infrastructure.avro.ShowcaseAvro
import io.dfox.commerce.infrastructure.avro.ProductAvro
import io.dfox.commerce.infrastructure.avro.ProductFamilyAvro
import io.dfox.commerce.infrastructure.avro.ReservationAvro
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.infrastructure.avro.ShopperAvro
import io.dfox.commerce.infrastructure.avro.StockAvro
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.infrastructure.messaging.OperationRecord
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import org.apache.kafka.common.config.TopicConfig
import kotlin.time.Duration.Companion.days
import kotlin.time.Duration.Companion.seconds

/**
 * Every topic, on Kafka. This is all the rest of the application sees of Kafka and Avro: each
 * property is an [EventLog] like any other, and [sweeper] says whether this node sweeps. It's made
 * with [open].
 */
class KafkaTopics private constructor(private val connection: KafkaConnection) : AutoCloseable {

    private val logs = mutableListOf<KafkaEventLog<*>>()

    /** The sales context's integration events */
    val sales: EventLog<SalesIntegrationEvent> = log(TopicSpecs.sales)
    /** The inventory context's integration events */
    val inventory: EventLog<InventoryIntegrationEvent> = log(TopicSpecs.inventory)
    /** The payments context's integration events */
    val payments: EventLog<PaymentsIntegrationEvent> = log(TopicSpecs.payments)
    /** The carts' events */
    val carts: EventLog<CartEvent> = log(TopicSpecs.carts)
    /** The shoppers' events */
    val shoppers: EventLog<ShopperEvent> = log(TopicSpecs.shoppers)
    /** The checkouts' events */
    val checkouts: EventLog<CheckoutEvent> = log(TopicSpecs.checkouts)
    /** The orders' events */
    val orders: EventLog<OrderEvent> = log(TopicSpecs.orders)
    /** The products' events */
    val products: EventLog<ProductEvent> = log(TopicSpecs.products)
    /** The attributes' events */
    val attributes: EventLog<AttributeEvent> = log(TopicSpecs.attributes)
    /** The product families' events */
    val productFamilies: EventLog<ProductFamilyEvent> = log(TopicSpecs.productFamilies)
    /** The showcases' events */
    val showcases: EventLog<ShowcaseEvent> = log(TopicSpecs.showcases)
    /** Each product's stock events */
    val stock: EventLog<InventoryEvent> = log(TopicSpecs.stock)
    /** The reservations' events */
    val reservations: EventLog<ReservationEvent> = log(TopicSpecs.reservations)
    /** The payment processor's webhooks */
    val paymentWebhooks: EventLog<PaymentEvent> = log(TopicSpecs.paymentWebhooks)
    /** The dead letters' events */
    val deadLetters: EventLog<DeadLetterEvent> = log(TopicSpecs.deadLetters)
    /** What services did and the errors they returned */
    val operations: EventLog<OperationRecord> = log(TopicSpecs.operations)

    private val kafkaSweeper = KafkaSweeper(connection, connection.topicName(KafkaConnection.SWEEPER))

    /** Whether this node is the one that sweeps and seeds */
    val sweeper: Sweeper = kafkaSweeper

    /** Opens [spec]'s log, to be closed with the others */
    private fun <E : Any> log(spec: TopicSpec<E>): EventLog<E> =
        KafkaEventLog(spec, mappingOf(spec), connection).also { logs.add(it) }

    /**
     * Leaves every group, which hands this node's partitions on before its connection closes, and
     * closes the connection
     */
    override fun close() {
        kafkaSweeper.close()
        logs.forEach { it.close() }
        connection.close()
    }

    /** Opens the topics */
    companion object {
        /** How each topic's events are written, by its name */
        private val MAPPINGS: Map<String, AvroMapping<*>> = mapOf(
            TopicSpecs.sales.name to SalesAvro,
            TopicSpecs.inventory.name to InventoryAvro,
            TopicSpecs.payments.name to PaymentsAvro,
            TopicSpecs.carts.name to CartAvro,
            TopicSpecs.shoppers.name to ShopperAvro,
            TopicSpecs.checkouts.name to CheckoutAvro,
            TopicSpecs.orders.name to OrderAvro,
            TopicSpecs.products.name to ProductAvro,
            TopicSpecs.attributes.name to AttributeAvro,
            TopicSpecs.productFamilies.name to ProductFamilyAvro,
            TopicSpecs.showcases.name to ShowcaseAvro,
            TopicSpecs.stock.name to StockAvro,
            TopicSpecs.reservations.name to ReservationAvro,
            TopicSpecs.paymentWebhooks.name to PaymentWebhookAvro,
            TopicSpecs.deadLetters.name to DeadLetterAvro,
            TopicSpecs.operations.name to OperationAvro
        )

        /**
         * Finds how a topic's events are written.
         *
         * @param spec the topic, which must be one of the application's
         * @return its mapping
         * @throws IllegalArgumentException if it isn't one of the application's topics
         */
        @Suppress("UNCHECKED_CAST")
        internal fun <E : Any> mappingOf(spec: TopicSpec<E>): AvroMapping<E> =
            MAPPINGS[spec.name] as AvroMapping<E>? ?: throw IllegalArgumentException("${spec.name} isn't one of the application's topics")

        /** How long the operations topic keeps records: every refused request adds to it, so only the last week */
        private val OPERATIONS_RETENTION = 7.days

        /** The other topics are where the application's state is kept, so they keep every record */
        private const val KEEP_FOREVER = "-1"

        /**
         * Connects to the broker, makes any topic that's missing, and returns once this node has joined the
         * group that picks the sweeper.
         *
         * @param config where the broker is, and how topics are named and made
         * @param reset whether to delete every topic and consumer group under the config's prefix first,
         * for a fresh start
         * @param meters where each group's consumer, such as a subscription's, reports how far behind it is
         * @return the topics
         * @throws IllegalStateException if a topic has a different number of partitions from [config]'s,
         * such as one made before that changed, since its keys would be in other partitions from where they
         * belong now
         */
        fun open(config: KafkaConfig, reset: Boolean, meters: MeterRegistry = CompositeMeterRegistry()): KafkaTopics {
            val connection = KafkaConnection(config, meters)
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
            connection.createTopic(connection.topicName(KafkaConnection.SWEEPER), partitions = 1)
            retentions.keys.map { connection.topicName(it.name) }.forEach { topic ->
                val partitions = connection.partitionsOf(topic).size
                if (partitions != config.partitions) {
                    connection.close()
                    throw IllegalStateException(
                        "$topic has $partitions partitions, where every topic needs ${config.partitions}. " +
                            "Keys would be in other partitions from where they belong, so run ./reset.sh to start afresh."
                    )
                }
            }
            return KafkaTopics(connection).also { topics -> topics.kafkaSweeper.awaitAssignment(ASSIGNMENT_WAIT) }
        }

        /**
         * How long to wait to join the sweeper's group: a rebalance takes a few seconds, and longer with
         * nodes joining together
         */
        private val ASSIGNMENT_WAIT = 60.seconds

        /** Every topic but the sweeper's */
        private val ALL = listOf(
            TopicSpecs.sales,
            TopicSpecs.inventory,
            TopicSpecs.payments,
            TopicSpecs.carts,
            TopicSpecs.shoppers,
            TopicSpecs.checkouts,
            TopicSpecs.orders,
            TopicSpecs.products,
            TopicSpecs.attributes,
            TopicSpecs.productFamilies,
            TopicSpecs.showcases,
            TopicSpecs.stock,
            TopicSpecs.reservations,
            TopicSpecs.paymentWebhooks,
            TopicSpecs.deadLetters
        )
    }
}
