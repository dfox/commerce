package io.dfox.commerce.infrastructure.catalog.attribute

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.attribute.*
import io.dfox.commerce.infrastructure.avro.AttributeAvro
import io.dfox.commerce.infrastructure.messaging.AggregateLog
import io.dfox.commerce.infrastructure.messaging.EventSourcedAggregateRepository
import io.dfox.commerce.infrastructure.messaging.InMemoryEventLog
import io.dfox.commerce.infrastructure.messaging.IndexMembers
import io.dfox.commerce.infrastructure.messaging.StoreBatch
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.store.InMemoryStore
import io.dfox.commerce.infrastructure.store.Store
import io.dfox.commerce.infrastructure.store.ValueSpec

/**
 * Attributes saved as their events in the attributes topic, with each attribute's current state
 * kept in the store, and indexed by when it was created, oldest first, for the admin's list.
 * Nothing about an attribute has to be unique, so its own lock is all a save needs.
 */
class EventSourcedAttributeRepository(
    attributes: AggregateLog<AttributeEvent> = AggregateLog(InMemoryEventLog(TopicSpecs.attributes)),
    store: Store = InMemoryStore()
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
    }

    companion object {
        val ATTRIBUTES = ValueSpec<Attribute>("attributes")
        const val OLDEST_FIRST = "attributes-oldest-first"

        // An attribute's place never changes, since it's when the attribute was created
        private fun memberOf(cursor: AttributeCursor) = IndexMembers.soonestFirst(cursor.createdAt, cursor.attributeId.value)
    }
}
