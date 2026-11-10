package io.dfox.commerce.api

import io.dfox.commerce.service.MessagingStatus
import io.dfox.commerce.service.RelayStatus

/** How far events have got between contexts */
data class Messaging(val relays: List<Relay>, val subscriptions: List<Subscription>)

/** [pending] events are in [source]'s outbox but not yet in its log */
data class Relay(val source: String, val pending: Int)

fun MessagingStatus.toApi(): Messaging =
    Messaging(relays.map { it.toApi() }, subscriptions.map { it.toApi() })

fun RelayStatus.toApi(): Relay = Relay(source, pending)
