package io.dfox.commerce.domain

/**
 * A fact that a bounded context publishes for the others, from its published package. Unlike a
 * domain event, which is internal and free to change, it's a contract, so it holds only what
 * other contexts need.
 */
interface IntegrationEvent
