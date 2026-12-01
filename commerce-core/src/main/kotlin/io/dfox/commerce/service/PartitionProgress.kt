package io.dfox.commerce.service

/**
 * How far a subscription has got through one partition of a log.
 *
 * @property partition the partition's number
 * @property handled how many of its events the subscription has handled
 * @property end how many events it has
 */
data class PartitionProgress(val partition: Int, val handled: Long, val end: Long)
