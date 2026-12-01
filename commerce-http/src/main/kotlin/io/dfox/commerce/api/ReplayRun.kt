package io.dfox.commerce.api

import io.dfox.commerce.service.backoffice.ReplayRunView

/**
 * What replaying a subscription's dead letters did.
 *
 * @property replayed how many were handled
 * @property failed how many failed again and are still waiting
 * @property skipped how many were left for later, such as one waiting behind another with the same
 * key that failed
 */
data class ReplayRun(val replayed: Int, val failed: Int, val skipped: Int)

/**
 * Maps what a replay did for clients.
 *
 * @return its [ReplayRun]
 */
fun ReplayRunView.toApi(): ReplayRun = ReplayRun(replayed, failed, skipped)
