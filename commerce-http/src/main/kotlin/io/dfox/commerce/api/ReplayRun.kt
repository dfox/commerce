package io.dfox.commerce.api

import io.dfox.commerce.service.backoffice.ReplayRunView

/** What replaying a subscription's dead letters did */
data class ReplayRun(val replayed: Int, val failed: Int, val skipped: Int)

fun ReplayRunView.toApi(): ReplayRun = ReplayRun(replayed, failed, skipped)
