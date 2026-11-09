package io.dfox.commerce.api

import io.dfox.commerce.service.SubscriptionStatus

/**
 * How far one context's subscription to another's events has got. [behind] is how many events
 * it has still to handle, and [lastError] is why its latest attempt failed, if it did.
 */
data class Subscription(
    val name: String,
    val source: String,
    val checkpoint: Long,
    val head: Long,
    val behind: Long,
    val parked: Int,
    val lastError: String?
)

fun SubscriptionStatus.toApi(): Subscription =
    Subscription(
        name,
        source,
        checkpoint,
        head,
        behind,
        parked,
        lastError
    )
