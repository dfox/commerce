package io.dfox.commerce.service

/** Where the subscriptions between contexts report how far they've got */
interface SubscriptionMonitor {
    suspend fun findStatuses(): List<SubscriptionStatus>
}
