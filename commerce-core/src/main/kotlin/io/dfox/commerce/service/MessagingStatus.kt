package io.dfox.commerce.service

/** How far events have got between contexts: from each outbox to its log, and from each log to its subscribers */
data class MessagingStatus(val relays: List<RelayStatus>, val subscriptions: List<SubscriptionStatus>)
