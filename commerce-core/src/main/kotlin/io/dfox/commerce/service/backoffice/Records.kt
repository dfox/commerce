package io.dfox.commerce.service.backoffice

import io.dfox.commerce.domain.Page
import io.dfox.commerce.service.Actor
import kotlin.uuid.Uuid

/**
 * Every record from every topic, found by the work it was written for, rather than by the entity it
 * changed. It's a tool for looking into what happened, which may be a little behind the topics.
 */
interface Records {
    /**
     * Finds a page of what one piece of work led to, such as a request, oldest first, as it
     * happened.
     *
     * @param correlationId the work's correlation ID
     * @param after the place to start after, or null to start with the oldest
     * @param size the most records the page holds
     * @return the page, which is empty if there are no such records
     */
    suspend fun findByCorrelationId(correlationId: Uuid, after: RecordCursor?, size: Int): Page<RecordView, RecordCursor>

    /**
     * Finds a page of everything done for one actor, across every request and run, newest first.
     *
     * @param actor the actor
     * @param after the place to start after, or null to start with the newest
     * @param size the most records the page holds
     * @return the page, which is empty if there are no such records
     */
    suspend fun findByActor(actor: Actor, after: RecordCursor?, size: Int): Page<RecordView, RecordCursor>
}
