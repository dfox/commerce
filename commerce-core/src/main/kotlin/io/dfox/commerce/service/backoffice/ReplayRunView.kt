package io.dfox.commerce.service.backoffice

/**
 * What replaying a subscription's dead letters did: how many were handled, how many failed again
 * and are still waiting, and how many were left for later, such as one waiting behind another
 * with the same key that failed
 */
data class ReplayRunView(val replayed: Int, val failed: Int, val skipped: Int)
