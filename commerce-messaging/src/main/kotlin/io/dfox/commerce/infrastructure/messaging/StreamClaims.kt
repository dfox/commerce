package io.dfox.commerce.infrastructure.messaging

/**
 * Where nodes claim the streams they take over, kept outside the logs, such as in a shared store,
 * so that it outlives every node. Each claim's epoch is later than any before it, which is what
 * lets a claim marker fence off whoever held the stream before.
 */
interface StreamClaims {
    /** Claims [stream], returning an epoch later than any it has been claimed with before */
    suspend fun claim(stream: String): Long

    /** The epoch [stream] was last claimed with, or [EventLog.UNFENCED] if it never has been */
    suspend fun latest(stream: String): Long
}
