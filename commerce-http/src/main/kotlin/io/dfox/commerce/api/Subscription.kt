package io.dfox.commerce.api

import io.dfox.commerce.service.SubscriptionStatus

/**
 * How far one context's subscription to another's events has got.
 *
 * @property name the subscription's name, such as `inventory-from-sales`
 * @property source the log it reads, such as `sales`
 * @property backlog how many events it has still to handle
 * @property deadLetters how many events that failed too often are waiting for a person
 * @property lastError why its latest attempt failed, or null if it didn't
 * @property partitions the detail for each partition, for a log that has them
 */
data class Subscription(
    val name: String,
    val source: String,
    val backlog: Long,
    val deadLetters: Int,
    val lastError: String?,
    val partitions: List<PartitionProgress>
)

/**
 * How far a subscription has got in one partition.
 *
 * @property partition the partition's number
 * @property handled how many of its events the subscription has handled
 * @property end how many events it has
 */
data class PartitionProgress(val partition: Int, val handled: Long, val end: Long)

/**
 * Maps how far a subscription has got for clients.
 *
 * @return its [Subscription]
 */
fun SubscriptionStatus.toApi(): Subscription =
    Subscription(
        name,
        source,
        backlog,
        deadLetters,
        lastError,
        partitions = partitions.map { PartitionProgress(it.partition, it.handled, it.end) }
    )
