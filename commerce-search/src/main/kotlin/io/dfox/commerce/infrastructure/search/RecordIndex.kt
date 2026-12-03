package io.dfox.commerce.infrastructure.search

/**
 * Where records from every log are kept, so they can be found by the work they were written for: a
 * correlation ID, for everything one request or run led to, or an actor, for everything done for
 * someone. A record is written under its ID, so writing it again changes nothing, and nothing is
 * ever taken out, so it holds what the logs held when they were read.
 */
interface RecordIndex {
    /**
     * Writes records, or writes them again, in one go.
     *
     * @param records the records
     */
    suspend fun putAll(records: Collection<RecordDocument>)

    /**
     * Finds a page of the records written for one correlation ID, oldest first, as the work
     * happened.
     *
     * @param correlationId the correlation ID
     * @param after the place to start after, or null to start with the oldest
     * @param limit the most records the page holds
     * @return the page, which is empty if there are none
     */
    suspend fun findByCorrelationId(correlationId: String, after: RecordPlace?, limit: Int): RecordPage

    /**
     * Finds a page of the records written for one actor, newest first, as what they did last is
     * what's looked for first.
     *
     * @param actor the actor, as a record's header names them
     * @param after the place to start after, or null to start with the newest
     * @param limit the most records the page holds
     * @return the page, which is empty if there are none
     */
    suspend fun findByActor(actor: String, after: RecordPlace?, limit: Int): RecordPage

    /** Returns once a find sees everything written before it was called, for a rebuild and tests */
    suspend fun refresh()

    /**
     * Says whether the index has been built from every log, which [markBuilt] records.
     *
     * @return true if it has
     */
    suspend fun isBuilt(): Boolean

    /** Records that the index has been built from every log */
    suspend fun markBuilt()
}
