package io.dfox.commerce.api

import io.dfox.commerce.service.MessagingStatus

/**
 * How far events have got between contexts.
 *
 * @property subscriptions each context's subscription to another's events
 */
data class Messaging(val subscriptions: List<Subscription>)

/**
 * Maps how far events have got for clients.
 *
 * @return its [Messaging]
 */
fun MessagingStatus.toApi(): Messaging = Messaging(subscriptions.map { it.toApi() })
