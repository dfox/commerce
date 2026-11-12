package io.dfox.commerce.infrastructure.messaging

/** Where a subscription records a record it gave up on, for a person to look at and replay */
fun interface DeadLetterRecorder {
    suspend fun record(deadLettered: EventDeadLettered)

    companion object {
        /** Records nothing, for a test that doesn't look at dead letters */
        val NONE = DeadLetterRecorder { }
    }
}
