package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.DomainError

/**
 * An aggregate that takes commands, rather than events a service proposes, since its changes
 * can't be checked against a version, such as a product's stock, which many checkouts change at
 * once. Its task runs each command against the aggregate as it is with [decide], one at a time,
 * so none of them conflict, and saves the event it makes, if any, as [aggregate] saves an event.
 * A command is written as [encode] writes it, and [keyOf] gives its aggregate's key.
 */
internal class CommandSpec<C : Any, E : Any, S : Any>(
    val aggregate: AggregateSpec<E, S>,
    val encode: (C) -> ByteArray,
    val decode: (ByteArray) -> C,
    val keyOf: (C) -> String,
    val decide: (S?, C) -> Result<E?, DomainError>
)
