package io.dfox.commerce.domain

/**
 * Something that happened in the domain. Each family of events is sealed in its own package, which
 * is what lets a mapping over one be exhaustive, so this is only a marker.
 */
interface DomainEvent
