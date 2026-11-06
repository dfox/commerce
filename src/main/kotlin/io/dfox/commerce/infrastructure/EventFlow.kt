package io.dfox.commerce.infrastructure

import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow

/** How many recent events a new subscriber to an event flow gets */
const val EVENT_REPLAY_SIZE = 5

/** How far behind an event flow's subscriber can fall before it misses events */
const val EVENT_BUFFER_SIZE = 1024

/**
 * A flow for publishing events and errors. Dropping the oldest means tryEmit never fails, and a
 * subscriber that falls too far behind misses some rather than holding up the publisher.
 */
fun <T> eventFlow(): MutableSharedFlow<T> =
    MutableSharedFlow(
        replay = EVENT_REPLAY_SIZE,
        extraBufferCapacity = EVENT_BUFFER_SIZE,
        onBufferOverflow = BufferOverflow.DROP_OLDEST
    )
