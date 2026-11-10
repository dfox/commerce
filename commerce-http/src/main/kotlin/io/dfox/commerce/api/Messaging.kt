package io.dfox.commerce.api

import io.dfox.commerce.service.MessagingStatus

/** How far events have got between contexts */
data class Messaging(val subscriptions: List<Subscription>)

fun MessagingStatus.toApi(): Messaging = Messaging(subscriptions.map { it.toApi() })
