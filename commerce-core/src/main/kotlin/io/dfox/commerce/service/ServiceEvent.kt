package io.dfox.commerce.service

import kotlin.time.Instant

/** Something a service did, which it reports to its [ServiceLog] */
interface ServiceEvent {
    /** When it happened */
    val createdAt: Instant
}

/** A run of background work that failed, with no caller to tell, which the next run tries again */
interface ServiceFailure : ServiceEvent {
    /** What went wrong */
    val cause: Exception
}
