package io.dfox.commerce.infrastructure.messaging.kafka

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
import io.dfox.commerce.infrastructure.avro.ProductAvro
import io.dfox.commerce.infrastructure.avro.ReservationAvro
import io.dfox.commerce.infrastructure.avro.SalesAvro
import io.dfox.commerce.infrastructure.avro.StockAvro
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogTransactions
import io.dfox.commerce.infrastructure.messaging.OperationRecord
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import org.apache.kafka.common.config.TopicConfig
import kotlin.time.Duration.Companion.days

/**
 * Every topic, on Kafka. This is all the rest of the application sees of Kafka and Avro: each
 * property is an [EventLog] like any other, and [transactions] publishes to several of them as one.
 */
class KafkaTopics private constructor(private val connection: KafkaConnection) : AutoCloseable {

    private val kafkaTransactions = KafkaTransactions(connection)

    private val logs = mutableListOf<KafkaEventLog<*>>()

    val transactions: LogTransactions = kafkaTransactions

    val sales: EventLog<SalesIntegrationEvent> = log(TopicSpecs.sales, SalesAvro)
    val inventory: EventLog<InventoryIntegrationEvent> = log(TopicSpecs.inventory, InventoryAvro)
    val payments: EventLog<PaymentsIntegrationEvent> = log(TopicSpecs.payments, PaymentsAvro)
    val carts: EventLog<CartEvent> = log(TopicSpecs.carts, CartAvro)
    val checkouts: EventLog<CheckoutEvent> = log(TopicSpecs.checkouts, CheckoutAvro)
    val orders: EventLog<OrderEvent> = log(TopicSpecs.orders, OrderAvro)
    val products: EventLog<ProductEvent> = log(TopicSpecs.products, ProductAvro)
    val stock: EventLog<InventoryEvent> = log(TopicSpecs.stock, StockAvro)
    val reservations: EventLog<ReservationEvent> = log(TopicSpecs.reservations, ReservationAvro)
    val paymentWebhooks: EventLog<PaymentEvent> = log(TopicSpecs.paymentWebhooks, PaymentWebhookAvro)
    val deadLetters: EventLog<DeadLetterEvent> = log(TopicSpecs.deadLetters, DeadLetterAvro)
    val operations: EventLog<OperationRecord> = log(TopicSpecs.operations, OperationAvro)

    private fun <E : Any> log(spec: TopicSpec<E>, mapping: AvroMapping<E>): EventLog<E> =
        KafkaEventLog(spec, mapping, connection).also { logs.add(it) }

    override fun close() {
        logs.forEach { it.close() }
        kafkaTransactions.close()
        connection.close()
    }

    companion object {
        // Every refused request adds to it, so it keeps only the last week
        private val OPERATIONS_RETENTION = 7.days

        // The other topics are where the application's state is kept, so they keep every record
        private const val KEEP_FOREVER = "-1"

        /**
         * Connects to the broker in [config], and makes any topic that's missing. With [reset], it
         * first deletes every topic and consumer group under the config's prefix. The repositories
         * are in memory and start empty, so without a reset, events from before a restart would
         * name orders and carts that no longer exist, and the subscriptions would give up on them as dead letters.
         */
        fun open(config: KafkaConfig, reset: Boolean): KafkaTopics {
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
            return KafkaTopics(connection)
        }

        private val ALL = listOf(
            TopicSpecs.sales,
            TopicSpecs.inventory,
            TopicSpecs.payments,
            TopicSpecs.carts,
            TopicSpecs.checkouts,
            TopicSpecs.orders,
            TopicSpecs.products,
            TopicSpecs.stock,
            TopicSpecs.reservations,
            TopicSpecs.paymentWebhooks,
            TopicSpecs.deadLetters
        )
    }
}
