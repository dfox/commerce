package io.dfox.commerce.service.backoffice

/**
 * What replaying a subscription's dead letters did.
 *
 * @property replayed how many were handled
 * @property failed how many failed again and are still waiting
 * @property skipped how many were left for later, such as one waiting behind another with the same
 * key that failed
 */
data class ReplayRunView(val replayed: Int, val failed: Int, val skipped: Int)
