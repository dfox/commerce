package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getOrThrow
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import java.util.Base64

/** What came of a command, as its processor replies, which a repository reads as its own errors */
internal sealed interface CommandReply {
    /** The event was saved */
    data object Accepted : CommandReply

    /** The event creates an aggregate that exists already */
    data object AlreadyExists : CommandReply

    /** The event creates an aggregate that once existed and was removed, whose ID can't be used again */
    data object Removed : CommandReply

    /** The event follows on from an aggregate that doesn't exist */
    data object NotFound : CommandReply

    /**
     * The event didn't follow on from the aggregate's version.
     *
     * @property current the version the aggregate is at
     */
    data class Conflict(val current: Int) : CommandReply

    /**
     * Another aggregate has one of the unique keys a creation claims.
     *
     * @property key the key
     */
    data class Duplicate(val key: String) : CommandReply

    /**
     * The aggregate refused the event, which only a bug causes, since a service only proposes what
     * a command on the aggregate made.
     *
     * @property reason why
     */
    data class Refused(val reason: String) : CommandReply

    /**
     * The domain refused the command, as the repository would have.
     *
     * @property error why
     */
    data class Rejected(val error: DomainError) : CommandReply

    /**
     * A command was handled.
     *
     * @property sequenceNumber the sequence number of the event it saved, or null if it saved none
     */
    data class Handled(val sequenceNumber: Int?) : CommandReply

    /**
     * The payment processor answered a call.
     *
     * @property answer its answer
     */
    data class Answered(val answer: ProcessorAnswer) : CommandReply

    /**
     * Writes the reply as text, for the replies topic.
     *
     * @return the reply, which [parse] reads back
     */
    fun encoded(): String =
        when (this) {
            Accepted -> ACCEPTED
            AlreadyExists -> ALREADY_EXISTS
            Removed -> REMOVED
            NotFound -> NOT_FOUND
            is Conflict -> "$CONFLICT:$current"
            is Duplicate -> "$DUPLICATE:$key"
            is Refused -> "$REFUSED:$reason"
            // The error is Avro, written as text so every reply is
            is Rejected -> "$REJECTED:" + Base64.getEncoder().encodeToString(RemoteAvro.encodeRefusal(error))
            is Handled -> "$HANDLED:${sequenceNumber ?: ""}"
            is Answered -> "$ANSWERED:" + Base64.getEncoder().encodeToString(RemoteAvro.encodeAnswer(answer))
        }

    /** Reads replies back */
    companion object {
        private const val ACCEPTED = "accepted"
        private const val ALREADY_EXISTS = "already-exists"
        private const val REMOVED = "removed"
        private const val NOT_FOUND = "not-found"
        private const val CONFLICT = "conflict"
        private const val DUPLICATE = "duplicate"
        private const val REFUSED = "refused"
        private const val REJECTED = "rejected"
        private const val HANDLED = "handled"
        private const val ANSWERED = "answered"

        /**
         * Reads a reply that [encoded] wrote.
         *
         * @param text the reply as text
         * @return the reply
         * @throws IllegalStateException if it can't be read, which is a bug, since only a processor
         * writes them
         */
        fun parse(text: String): CommandReply =
            when {
                text == ACCEPTED -> Accepted
                text == ALREADY_EXISTS -> AlreadyExists
                text == REMOVED -> Removed
                text == NOT_FOUND -> NotFound
                text.startsWith("$CONFLICT:") -> Conflict(text.substringAfter(':').toInt())
                text.startsWith("$DUPLICATE:") -> Duplicate(text.substringAfter(':'))
                text.startsWith("$REFUSED:") -> Refused(text.substringAfter(':'))
                text.startsWith("$REJECTED:") ->
                    Rejected(
                        RemoteAvro.decodeRefusal(Base64.getDecoder().decode(text.substringAfter(':')))
                            .getOrThrow { error -> IllegalStateException("Unreadable refusal: ${error.reason}") }
                    )
                text.startsWith("$HANDLED:") -> Handled(text.substringAfter(':').takeIf { it.isNotEmpty() }?.toInt())
                text.startsWith("$ANSWERED:") ->
                    Answered(
                        RemoteAvro.decodeAnswer(Base64.getDecoder().decode(text.substringAfter(':')))
                            .getOrThrow { error -> IllegalStateException("Unreadable answer: ${error.reason}") }
                    )
                else -> throw IllegalStateException("Unreadable reply to a command: $text")
            }
    }
}
