package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.service.ServiceError

/**
 * A record that couldn't be read as an event, such as one of a type its reader doesn't know.
 *
 * @property reason why it couldn't be read
 */
data class EventDecodeFailed(val reason: String): ServiceError
