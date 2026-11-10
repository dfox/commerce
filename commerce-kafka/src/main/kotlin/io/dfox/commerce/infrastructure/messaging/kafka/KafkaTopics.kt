package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.inventory.InventoryEvent
import io.dfox.commerce.domain.inventory.published.InventoryIntegrationEvent
import io.dfox.commerce.domain.payments.PaymentEvent
import io.dfox.commerce.domain.payments.published.PaymentsIntegrationEvent
import io.dfox.commerce.domain.sales.cart.CartEvent
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.OperationRecord
import io.dfox.commerce.infrastructure.messaging.TopicSpec
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import org.apache.kafka.common.config.TopicConfig
import kotlin.time.Duration.Companion.days

/**
 * Every topic, on Kafka. This is all the rest of the application sees of Kafka and Avro: each
 * property is an [EventLog] like any other.
 */
class KafkaTopics private constructor(private val connection: KafkaConnection) : AutoCloseable {

    val sales: EventLog<SalesIntegrationEvent> = log(TopicSpecs.sales, SalesAvro)
    val inventory: EventLog<InventoryIntegrationEvent> = log(TopicSpecs.inventory, InventoryAvro)
    val payments: EventLog<PaymentsIntegrationEvent> = log(TopicSpecs.payments, PaymentsAvro)
    val carts: EventLog<CartEvent> = log(TopicSpecs.carts, CartAvro)
    val checkouts: EventLog<CheckoutEvent> = log(TopicSpecs.checkouts, CheckoutAvro)
    val orders: EventLog<OrderEvent> = log(TopicSpecs.orders, OrderAvro)
    val products: EventLog<ProductEvent> = log(TopicSpecs.products, ProductAvro)
    val stock: EventLog<InventoryEvent> = log(TopicSpecs.stock, StockAvro)
    val paymentWebhooks: EventLog<PaymentEvent> = log(TopicSpecs.paymentWebhooks, PaymentWebhookAvro)
    val operations: EventLog<OperationRecord> = log(TopicSpecs.operations, OperationAvro)

    private fun <E : Any> log(spec: TopicSpec<E>, mapping: AvroMapping<E>): EventLog<E> =
        KafkaEventLog(spec, mapping, connection)

    override fun close() = connection.close()

    companion object {
        // Every refused request adds to it, so it keeps only the last week
        private val OPERATIONS_RETENTION = 7.days

        /**
         * Connects to the broker in [config], and makes any topic that's missing. With [reset], it
         * first deletes every topic and consumer group under the config's prefix. The repositories
         * are in memory and start empty, so without a reset, events from before a restart would
         * name orders and carts that no longer exist, and the subscriptions would park them.
         */
        fun open(config: KafkaConfig, reset: Boolean): KafkaTopics {
            val connection = KafkaConnection(config)
            if (reset) {
                connection.reset()
            }
            ALL.forEach { spec -> connection.createTopic(connection.topicName(spec.name)) }
            connection.createTopic(
                connection.topicName(TopicSpecs.operations.name),
                configs = mapOf(TopicConfig.RETENTION_MS_CONFIG to OPERATIONS_RETENTION.inWholeMilliseconds.toString())
            )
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
            TopicSpecs.paymentWebhooks
        )
    }
}
