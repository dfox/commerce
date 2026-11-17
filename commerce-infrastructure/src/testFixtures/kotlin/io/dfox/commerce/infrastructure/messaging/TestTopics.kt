package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.infrastructure.TestServers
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

/** Every topic, on the test's own logs, as a node that sweeps as [sweeper] says, which is always unless a test says otherwise */
fun TestServers.topics(sweeper: Sweeper = SoleSweeper): Topics =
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
        operations = log(TopicSpecs.operations),
        sweeper = sweeper
    )
