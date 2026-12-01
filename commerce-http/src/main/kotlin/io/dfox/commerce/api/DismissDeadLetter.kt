package io.dfox.commerce.api

/**
 * A request to set a dead letter aside for good.
 *
 * @property reason why it shouldn't be handled
 */
data class DismissDeadLetter(val reason: String)
