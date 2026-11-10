package io.dfox.commerce.infrastructure.messaging

/**
 * Every topic on the broker. Each context's integration events are a contract with the others,
 * each family of domain events is the record of what its aggregates did, and operations holds
 * what services did and the errors they returned, for the people running the application.
 */
class Topics(
    val sales: EventLog = InMemoryEventLog("sales"),
    val inventory: EventLog = InMemoryEventLog("inventory"),
    val payments: EventLog = InMemoryEventLog("payments"),
    val carts: EventLog = InMemoryEventLog("carts"),
    val checkouts: EventLog = InMemoryEventLog("checkouts"),
    val orders: EventLog = InMemoryEventLog("orders"),
    val products: EventLog = InMemoryEventLog("products"),
    val stock: EventLog = InMemoryEventLog("stock"),
    val paymentWebhooks: EventLog = InMemoryEventLog("payment-webhooks"),
    // Every refused request adds to it, so it keeps only the newest
    val operations: EventLog = InMemoryEventLog("operations", retention = OPERATIONS_RETENTION)
) {
    val all: List<EventLog> =
        listOf(sales, inventory, payments, carts, checkouts, orders, products, stock, paymentWebhooks, operations)

    private companion object {
        const val OPERATIONS_RETENTION = 10_000
    }
}
