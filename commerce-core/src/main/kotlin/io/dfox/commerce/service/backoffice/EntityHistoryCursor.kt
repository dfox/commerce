package io.dfox.commerce.service.backoffice

/**
 * A place in an entity's log, which is newest first: the page after it starts with the event
 * before [sequenceNumber]
 */
data class EntityHistoryCursor(val sequenceNumber: Int)
