package io.dfox.commerce.domain

data class EntityWithEvent<T, E : DomainEvent>(val entity: T, val event: E)