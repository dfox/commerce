package io.dfox.commerce.service

/**
 * How far a subscription has got through a log.
 *
 * @property name the subscription's name, such as `inventory-from-sales`
 * @property source the log it reads, such as `sales`
 * @property backlog how many events it has still to handle
 * @property deadLetters how many events that failed too often are waiting for a person
 * @property lastError why the latest attempt failed, or null if it didn't
 * @property partitions the detail for each partition, for a log that has them
 */
data class SubscriptionStatus(
    val name: String,
    val source: String,
    val backlog: Long,
    val deadLetters: Int,
    val lastError: String?,
    val partitions: List<PartitionProgress>
)
