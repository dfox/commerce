package io.dfox.commerce.infrastructure.messaging

/** Where a subscription records a record it gave up on, for a person to look at and replay */
fun interface DeadLetterRecorder {
    /**
     * Records a record that the log set aside.
     *
     * @param deadLettered the record, with why and how often it failed
     */
    suspend fun record(deadLettered: EventDeadLettered)

    /** The recorders that every subscription can use */
    companion object {
        /** Records nothing, for a test that doesn't look at dead letters */
        val NONE = DeadLetterRecorder { }
    }
}
