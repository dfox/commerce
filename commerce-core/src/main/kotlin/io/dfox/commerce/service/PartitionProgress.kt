package io.dfox.commerce.service

/** A subscription has handled [handled] of the [end] events in one partition of a log */
data class PartitionProgress(val partition: Int, val handled: Long, val end: Long)
