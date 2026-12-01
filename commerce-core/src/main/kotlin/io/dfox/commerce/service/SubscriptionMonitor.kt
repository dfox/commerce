package io.dfox.commerce.service

/** Where the subscriptions between contexts report how far they've got */
interface SubscriptionMonitor {
    /**
     * Finds how far each subscription has got.
     *
     * @return every subscription's progress
     */
    suspend fun findStatus(): MessagingStatus
}
