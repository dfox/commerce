package io.dfox.commerce.service

/**
 * How far events have got between contexts, from each log to its subscribers.
 *
 * @property subscriptions each subscription's progress
 */
data class MessagingStatus(val subscriptions: List<SubscriptionStatus>)
