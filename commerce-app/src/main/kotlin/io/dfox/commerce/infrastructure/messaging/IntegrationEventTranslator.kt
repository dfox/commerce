package io.dfox.commerce.infrastructure.messaging

import com.github.michaelbull.result.Ok
import io.dfox.commerce.service.ServiceLog

/**
 * Publishes to [target] what other contexts hear of each event in [source], as the consumer group
 * [name], so that saving an aggregate's change writes to its own log alone. [source] is the record
 * of truth, so it does an outbox's job: an event that was saved is translated sooner or later,
 * and one that wasn't never is. [translate] works from the event alone, since the aggregate may
 * have moved on by the time the event is read.
 *
 * [target] is an [AggregateLog], so that only the node that owns a stream writes to it, fenced as
 * a save is. An integration event has the key of the aggregate it comes from, so it goes to the
 * stream its event came from, which this node owns while it reads it.
 *
 * An integration event can be published twice: a node that stops after publishing one, before
 * acknowledging its event, publishes it again when the event comes again. The group acknowledges
 * each event before handling the next, so the second copy comes straight after the first among
 * what this translator publishes to the stream. A failure is retried as any subscription's is,
 * and an event that keeps failing becomes a dead letter, which stops its integration event until
 * someone replays it.
 */
class IntegrationEventTranslator<E : Any, I : Any>(
    name: String,
    source: EventLog<E>,
    private val target: AggregateLog<I>,
    serviceLog: ServiceLog,
    deadLetters: DeadLetterRecorder = DeadLetterRecorder.NONE,
    ownership: Ownership = SoleOwner,
    private val translate: (E) -> I?
) {
    val subscription = Subscription(name, source, serviceLog, deadLetters, ownership) { event ->
        translate(event)?.let { told -> target.record(told) }
        Ok(Unit)
    }
}
