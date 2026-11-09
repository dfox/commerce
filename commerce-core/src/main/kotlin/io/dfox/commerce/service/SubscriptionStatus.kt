package io.dfox.commerce.service

/**
 * How far a subscription has got through [source]'s log: it has handled everything up to
 * [checkpoint], and the log's latest event is at [head]. [parked] events failed too often and were
 * set aside, and [lastError] is why the latest attempt failed, if it did.
 */
data class SubscriptionStatus(
    val name: String,
    val source: String,
    val checkpoint: Long,
    val head: Long,
    val parked: Int,
    val lastError: String?
) {
    /** How many events it has still to handle, which is how far it lags behind */
    val behind: Long
        get() = head - checkpoint
}
