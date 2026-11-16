package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.StoredMapping

/**
 * One kind of aggregate whose saves go through Kafka Streams as commands, named [name], as its
 * topic is. A command is the event a service proposes, written as [events] writes it to the topic,
 * and it's accepted if it [creates] an aggregate that doesn't exist yet, or follows on from the
 * version of one that does, as a repository's save checks now. [apply] gives the aggregate after
 * it, which is kept as [state] writes it, or null for an event that [removes] it, as an expired
 * cart is removed. A removed aggregate's ID can't be used again. [indexesOf] names the places in its lists an aggregate
 * has, each of which reads back as its key, so lists come a page at a time in order.
 *
 * A creation that claims one of [uniqueKeysOf] that another aggregate has already is refused. Only
 * the task that owns the partition checks it, so aggregates that share a unique key must share a
 * partition, which their IDs are made to. With [keepsHistory], every event and every version is
 * kept too, for an aggregate whose past is read often, such as a product a cart shows as it was.
 * Each of [publications] says what other contexts hear of an event that's saved.
 */
internal class AggregateSpec<E : Any, S : Any>(
    val name: String,
    val events: AvroMapping<E>,
    val state: StoredMapping<S>,
    val keyOf: (E) -> String,
    val sequenceNumberOf: (E) -> Int,
    val creates: (E) -> Boolean,
    val versionOf: (S) -> Int,
    val apply: (S?, E) -> S?,
    val removes: (E) -> Boolean = { false },
    val indexesOf: (S) -> List<String> = { emptyList() },
    val uniqueKeysOf: (E) -> List<String> = { emptyList() },
    val keepsHistory: Boolean = false,
    val publications: List<Publication<E, *>> = emptyList()
)
