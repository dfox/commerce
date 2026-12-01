package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.DomainError

/**
 * An aggregate that takes commands, rather than events a service proposes, since its changes
 * can't be checked against a version, such as a product's stock, which many checkouts change at
 * once. Its task runs each command against the aggregate as it is, one at a time, so none of them
 * conflict, and saves the event it makes, if any, as [aggregate] saves an event.
 *
 * @property aggregate how the aggregate and its events are saved
 * @property encode writes a command
 * @property decode reads a command that [encode] wrote
 * @property keyOf the key of the aggregate a command is for
 * @property decide runs a command against the aggregate, or null if there's none, giving the event
 * it makes, null if it changes nothing, or the domain's error if it's refused
 */
internal class CommandSpec<C : Any, E : Any, S : Any>(
    val aggregate: AggregateSpec<E, S>,
    val encode: (C) -> ByteArray,
    val decode: (ByteArray) -> C,
    val keyOf: (C) -> String,
    val decide: (S?, C) -> Result<E?, DomainError>
)
