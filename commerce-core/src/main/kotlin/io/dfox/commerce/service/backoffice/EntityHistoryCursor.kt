package io.dfox.commerce.service.backoffice

/**
 * A place in an entity's log, which is newest first.
 *
 * @property sequenceNumber the event the page after it starts before
 */
data class EntityHistoryCursor(val sequenceNumber: Int)
