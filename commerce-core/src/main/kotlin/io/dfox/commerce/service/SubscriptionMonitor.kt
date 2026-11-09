package io.dfox.commerce.service

/** Where the relays and subscriptions between contexts report how far they've got */
interface SubscriptionMonitor {
    suspend fun findStatus(): MessagingStatus
}
