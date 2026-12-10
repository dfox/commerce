package io.dfox.commerce.service.backoffice

import io.dfox.commerce.service.Actor
import kotlin.time.Instant
import kotlin.uuid.Uuid

/**
 * One record from a topic, as the back office shows it, whatever kind it is: a domain event, what
 * one context told another, or a service's error. Only a person reads it, so rather than a type for
 * every kind, it holds the record as the application's log writes it.
 *
 * @property id what tells it apart from every other record: its topic and its place there, written
 * so that a topic's records sort in order
 * @property log the topic it's in, such as "carts"
 * @property key the key it was published under, such as a cart's ID
 * @property type what kind of record it is, such as "CartItemAdded"
 * @property level how a log treats it: "ERROR" for a failure, "WARN" for a refusal, and "INFO" for
 * anything else
 * @property writtenAt when it was written, as its writer stamped it, which for an aggregate's event
 * is when the command that saved it was sent
 * @property correlationId the work it was written for, or null if it doesn't say
 * @property actor who started that work, or null if it doesn't say
 * @property via the subscription or job that wrote it, or null if the actor's own request did
 * @property details the record as JSON, as the application's log writes it
 */
data class RecordView(
    val id: String,
    val log: String,
    val key: String,
    val type: String,
    val level: String,
    val writtenAt: Instant,
    val correlationId: Uuid?,
    val actor: Actor?,
    val via: String?,
    val details: String
)
