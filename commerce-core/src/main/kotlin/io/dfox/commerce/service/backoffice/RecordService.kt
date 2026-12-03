package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.Page
import io.dfox.commerce.service.Actor
import kotlin.uuid.Uuid

/**
 * What a piece of work led to, and what was done for someone, across every context, so that a
 * shopper who quotes a request's correlation ID can be told what happened to it. It refuses
 * nothing: work that left no records has an empty page.
 *
 * @param records where every record is found
 */
class RecordService(private val records: Records) {
    /**
     * Finds a page of what one piece of work led to, oldest first.
     *
     * @param correlationId the work's correlation ID
     * @param after the place to start after, or null to start with the oldest
     * @param size the most records the page holds
     * @return the page, which is empty if the work left no records
     */
    suspend fun findByCorrelationId(correlationId: Uuid, after: RecordCursor? = null, size: Int = Page.SIZE): Page<RecordView, RecordCursor> =
        records.findByCorrelationId(correlationId, after, size)

    /**
     * Finds a page of everything done for one actor, newest first.
     *
     * @param actor the actor, such as a shopper
     * @param after the place to start after, or null to start with the newest
     * @param size the most records the page holds
     * @return the page, which is empty if nothing was done for them
     */
    suspend fun findByActor(actor: Actor, after: RecordCursor? = null, size: Int = Page.SIZE): Page<RecordView, RecordCursor> =
        records.findByActor(actor, after, size)
}
