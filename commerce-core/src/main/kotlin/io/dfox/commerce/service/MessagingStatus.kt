package io.dfox.commerce.service

/** How far events have got between contexts: from each log to its subscribers */
data class MessagingStatus(val subscriptions: List<SubscriptionStatus>)
