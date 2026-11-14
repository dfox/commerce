package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.TestServers
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.flow.toList

/** The type of each record's event, such as "CartCreated", or for an operation the type it reports, such as "CartRefused" */
suspend fun EventLog<*>.types(): List<String> =
    readAll().toList().map { record ->
        when (val event = record.event.unwrap()) {
            is OperationRecord -> event.type
            else -> event.javaClass.simpleName
        }
    }

/** Every event in the log, oldest first in each partition */
suspend fun <E : Any> EventLog<E>.events(): List<E> = readAll().toList().map { it.event.unwrap() }

/** [log] as an aggregate's store, owning every stream, as one node does */
fun <E : Any> storeIn(log: EventLog<E>): AggregateLog<E> = AggregateLog(log)

/** Publishes to [sales] what each of [source]'s events tells other contexts, as the group [name] */
fun <E : Any> salesTranslator(
    name: String,
    source: EventLog<E>,
    sales: EventLog<SalesIntegrationEvent>,
    translate: (E) -> SalesIntegrationEvent?
): Subscription<E> =
    IntegrationEventTranslator(name, source, storeIn(sales), RecordingServiceLog(), translate = translate).subscription

/** Every topic, on the test's own logs, as a node that owns every stream */
fun TestServers.topics(): Topics =
    Topics(
        sales = log(TopicSpecs.sales),
        inventory = log(TopicSpecs.inventory),
        payments = log(TopicSpecs.payments),
        carts = log(TopicSpecs.carts),
        checkouts = log(TopicSpecs.checkouts),
        orders = log(TopicSpecs.orders),
        products = log(TopicSpecs.products),
        attributes = log(TopicSpecs.attributes),
        stock = log(TopicSpecs.stock),
        reservations = log(TopicSpecs.reservations),
        paymentWebhooks = log(TopicSpecs.paymentWebhooks),
        deadLetters = log(TopicSpecs.deadLetters),
        operations = log(TopicSpecs.operations)
    )
