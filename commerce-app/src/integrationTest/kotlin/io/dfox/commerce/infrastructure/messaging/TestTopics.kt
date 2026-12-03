package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.TestServers

/**
 * Every topic, on the test's own logs, as a node that sweeps as [sweeper] says, which is always
 * unless a test says otherwise, with [sales] as sales' log, which a test can wrap
 */
fun TestServers.topics(sweeper: Sweeper = SoleSweeper, sales: EventLog<SalesIntegrationEvent> = log(TopicSpecs.sales)): Topics =
    Topics(
        sales,
        inventory = log(TopicSpecs.inventory),
        payments = log(TopicSpecs.payments),
        carts = log(TopicSpecs.carts),
        shoppers = log(TopicSpecs.shoppers),
        checkouts = log(TopicSpecs.checkouts),
        orders = log(TopicSpecs.orders),
        products = log(TopicSpecs.products),
        attributes = log(TopicSpecs.attributes),
        productFamilies = log(TopicSpecs.productFamilies),
        showcases = log(TopicSpecs.showcases),
        stock = log(TopicSpecs.stock),
        reservations = log(TopicSpecs.reservations),
        paymentWebhooks = log(TopicSpecs.paymentWebhooks),
        deadLetters = log(TopicSpecs.deadLetters),
        operations = log(TopicSpecs.operations),
        sweeper = sweeper
    )
