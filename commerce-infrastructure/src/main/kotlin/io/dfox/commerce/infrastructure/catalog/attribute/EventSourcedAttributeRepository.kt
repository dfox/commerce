package io.dfox.commerce.infrastructure.catalog.attribute

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.*
import io.dfox.commerce.infrastructure.avro.AttributeAvro
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Attributes saved as their events in the attributes topic, with each attribute's current state
 * and its events kept in the store, each event under its own key for the admin's log of it.
 * Attributes are indexed by when they were created, oldest first, for the admin's list. Nothing about an attribute has to be unique, so its own lock is all a save needs.
 */
class EventSourcedAttributeRepository(
    attributes: AggregateLog<AttributeEvent>,
    store: Store
) : EventSourcedAggregateRepository<AttributeId, AttributeEvent, AttributeRepositoryError>(
    aggregates = attributes,
    store,
    keyOf = AttributeEvent::attributeId,
    mapping = AttributeAvro,
    family = AttributeRepositoryError::class
), AttributeRepository {

    override suspend fun findById(id: AttributeId): Attribute? = read(id) { store.find(ATTRIBUTES, id.toString()) }

    override suspend fun findByIds(ids: Set<AttributeId>): Map<AttributeId, Attribute> =
        read { store.findAll(ATTRIBUTES, ids.map { it.toString() }).values.associateBy { it.id } }

    override suspend fun findPage(after: AttributeCursor?, size: Int): Page<Attribute, AttributeCursor> =
        read {
            val members = store.findMembers(OLDEST_FIRST, after?.let { memberOf(it) }, size + 1)
            val keys = members.map { IndexMembers.idOf(it).toString() }
            val found = store.findAll(ATTRIBUTES, keys)
            Page.of(keys.asSequence().mapNotNull { found[it] }, size, AttributeCursor::of)
        }

    override suspend fun findEvents(attributeId: AttributeId, fromSequenceNumber: Int, toSequenceNumber: Int): List<AttributeEvent> =
        read(attributeId) {
            val current = store.find(ATTRIBUTES, attributeId.toString())
            if (current == null) {
                emptyList()
            }
            else {
                findEvents(attributeId, fromSequenceNumber.coerceAtLeast(0)..minOf(toSequenceNumber, current.version))
            }
        }

    // An attribute's sequence numbers start at 0, so version n is its first n + 1 events
    override suspend fun findVersion(id: AttributeId, version: Int): Attribute? =
        read(id) {
            val current = store.find(ATTRIBUTES, id.toString())
            if (current == null || version !in 0..current.version) null else Attribute.replay(findEvents(id, 0..version))
        }

    override suspend fun save(event: AttributeEvent): Result<Unit, AttributeRepositoryError> =
        saving(event) {
            val attribute = store.find(ATTRIBUTES, event.attributeId.toString())
            when {
                event is AttributeCreated && attribute != null -> Err(AttributeAlreadyExists(event.attributeId))
                event !is AttributeCreated && attribute == null -> Err(AttributeNotFound(event.attributeId))
                attribute != null && attribute.version != event.sequenceNumber - 1 ->
                    Err(AttributeVersionConflict(event.attributeId, attribute.version, event.sequenceNumber))
                else -> {
                    record(event)
                    Ok(Unit)
                }
            }
        }

    override suspend fun readAhead(events: List<AttributeEvent>, batch: StoreBatch) =
        batch.readAhead(ATTRIBUTES, events.filterNot { it is AttributeCreated }.map { it.attributeId.toString() })

    override suspend fun apply(event: AttributeEvent, batch: StoreBatch) {
        val key = event.attributeId.toString()
        val attribute = if (event is AttributeCreated) {
            Attribute.applyCreate(event).also { created -> batch.index(OLDEST_FIRST, memberOf(AttributeCursor.of(created))) }
        }
        else {
            val current = batch.find(ATTRIBUTES, key)
                ?: throw IllegalStateException("${event.attributeId} was changed before it was created")
            current.applyEvent(event)
        }
        batch.put(ATTRIBUTES, key, attribute)
        batch.put(EVENTS, eventKey(event.attributeId, event.sequenceNumber), event)
    }

    private suspend fun findEvents(id: AttributeId, sequenceNumbers: IntRange): List<AttributeEvent> {
        val keys = sequenceNumbers.map { eventKey(id, it) }
        val found = store.findAll(EVENTS, keys)
        return keys.map { key -> found[key] ?: throw IllegalStateException("No event $key, though its attribute is past it") }
    }

    companion object {
        val ATTRIBUTES = ValueSpec<Attribute>("attributes")
        val EVENTS = ValueSpec<AttributeEvent>("attribute-events")
        const val OLDEST_FIRST = "attributes-oldest-first"

        // An attribute's place never changes, since it's when the attribute was created
        private fun memberOf(cursor: AttributeCursor) = IndexMembers.soonestFirst(cursor.createdAt, cursor.attributeId.value)

        private fun eventKey(id: AttributeId, sequenceNumber: Int) = "$id/$sequenceNumber"
    }
}
