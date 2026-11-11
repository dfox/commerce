package io.dfox.commerce.service

/**
 * How far a subscription has got through [source]'s log. [backlog] is how many events it has still
 * to handle, [deadLetters] how many failed too often and were set aside, and [lastError] why the latest
 * attempt failed, if it did. [partitions] is the detail for a log that has them.
 */
data class SubscriptionStatus(
    val name: String,
    val source: String,
    val backlog: Long,
    val deadLetters: Int,
    val lastError: String?,
    val partitions: List<PartitionProgress>
)
