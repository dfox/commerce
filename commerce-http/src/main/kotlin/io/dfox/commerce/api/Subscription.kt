package io.dfox.commerce.api

import io.dfox.commerce.service.SubscriptionStatus

/**
 * How far one context's subscription to another's events has got. [backlog] is how many events
 * it has still to handle, [deadLetters] how many it gave up on are waiting for a person, and
 * [lastError] is why its latest attempt failed, if it did.
 */
data class Subscription(
    val name: String,
    val source: String,
    val backlog: Long,
    val deadLetters: Int,
    val lastError: String?,
    val partitions: List<PartitionProgress>
)

/** How many of the [end] events in one partition the subscription has handled */
data class PartitionProgress(val partition: Int, val handled: Long, val end: Long)

fun SubscriptionStatus.toApi(): Subscription =
    Subscription(
        name,
        source,
        backlog,
        deadLetters,
        lastError,
        partitions = partitions.map { PartitionProgress(it.partition, it.handled, it.end) }
    )
