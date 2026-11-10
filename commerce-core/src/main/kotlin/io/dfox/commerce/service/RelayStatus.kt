package io.dfox.commerce.service

/** [pending] events are in [source]'s outbox but not yet in its log */
data class RelayStatus(val source: String, val pending: Int)
