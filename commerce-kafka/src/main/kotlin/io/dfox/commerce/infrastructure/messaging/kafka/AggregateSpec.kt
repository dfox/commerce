package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.infrastructure.avro.AvroMapping
import io.dfox.commerce.infrastructure.avro.StoredMapping

/**
 * One kind of aggregate whose saves go through Kafka Streams as commands. A command is the event a
 * service proposes, and it's accepted if it creates an aggregate that doesn't exist yet, or follows
 * on from the version of one that does, as a repository's save checks now.
 *
 * Only the task that owns a partition checks what spans aggregates, such as a unique key, a refusal
 * from what the task holds, or a count, so aggregates that share one must share a partition, which
 * their IDs are made to.
 *
 * @property name the aggregate's name, as its topic is named, such as "carts"
 * @property events how its events are written to the topic
 * @property state how its state is written to the state topic
 * @property keyOf the key of the aggregate an event is for
 * @property sequenceNumberOf an event's sequence number
 * @property creates whether an event creates its aggregate
 * @property versionOf an aggregate's version, which the next event must follow on from
 * @property apply the aggregate after an event, from the aggregate before it, or null if it didn't
 * exist, giving null for an event that removes it
 * @property removes whether an event removes its aggregate, as an expired cart is removed, after
 * which its ID can't be used again
 * @property indexesOf the places in its lists an aggregate has, each of which reads back as its
 * key, so lists come a page at a time in order
 * @property uniqueKeysOf the unique keys a creation claims, such as a product's SKU, so that one
 * another aggregate has already claimed is refused
 * @property keepsHistory whether every event and every version is kept too, for an aggregate whose
 * past is read often, such as a product a cart shows as it was
 * @property publications what other contexts hear of an event that's saved
 * @property refusalOf the domain's own error for an event that follows on, from what its task
 * holds, such as a second open reservation for a holder, or null to accept it
 * @property notesOf what a saved event leaves in its task for such a check later, such as the
 * holder's latest reservation, by name
 * @property countsOf the counts an aggregate is in, such as the dead letters waiting from its
 * subscription, which every node reads without reading what they count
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
    val publications: List<Publication<E, *>> = emptyList(),
    val refusalOf: (E, TaskState<S>) -> DomainError? = { _, _ -> null },
    val notesOf: (E) -> Map<String, String> = { emptyMap() },
    val countsOf: (S) -> List<String> = { emptyList() }
)
