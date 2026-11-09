package io.dfox.commerce.domain

/**
 * A fact that a bounded context publishes for the others, from its published package. Unlike a
 * domain event, which is internal and free to change, it's a contract, so it holds only what
 * other contexts need.
 */
interface IntegrationEvent {
    /**
     * Events with the same key are kept in order, such as every event about one order. A log
     * splits its events across partitions by key, so this is what keeps related ones together.
     */
    val key: String
}
