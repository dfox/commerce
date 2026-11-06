package io.dfox.commerce.service

import kotlin.time.Instant

/** Something a service did that isn't a change to the domain, such as background work. */
sealed interface ServiceEvent {
    val createdAt: Instant
}

/** Background work failed, with no caller to report it to. The next run tries again. */
sealed interface ServiceFailure : ServiceEvent {
    val cause: Exception
}
