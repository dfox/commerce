package io.dfox.commerce.infrastructure.messaging.kafka

import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.domain.DomainError
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.avro.RemoteAvro
import java.util.Base64

/** What came of a command, as its processor replies, which a repository reads as its own errors */
internal sealed interface CommandReply {
    data object Accepted : CommandReply

    data object AlreadyExists : CommandReply

    data object NotFound : CommandReply

    /** The aggregate is at [current], which the command didn't follow on from */
    data class Conflict(val current: Int) : CommandReply

    /** Another aggregate has [key], one of the unique keys a creation claims */
    data class Duplicate(val key: String) : CommandReply

    /**
     * The aggregate refused the event for [reason], which only a bug causes, since a service only
     * proposes what a command on the aggregate made
     */
    data class Refused(val reason: String) : CommandReply

    /** The domain refused the command with [error], as the repository would have */
    data class Rejected(val error: DomainError) : CommandReply

    /** A command was handled, saving the event at [sequenceNumber], or nothing if it's null */
    data class Handled(val sequenceNumber: Int?) : CommandReply

    /** The payment processor answered a call with [answer] */
    data class Answered(val answer: ProcessorAnswer) : CommandReply

    fun encoded(): String =
        when (this) {
            Accepted -> ACCEPTED
            AlreadyExists -> ALREADY_EXISTS
            NotFound -> NOT_FOUND
            is Conflict -> "$CONFLICT:$current"
            is Duplicate -> "$DUPLICATE:$key"
            is Refused -> "$REFUSED:$reason"
            // The error is Avro, written as text so every reply is
            is Rejected -> "$REJECTED:" + Base64.getEncoder().encodeToString(RemoteAvro.encodeRefusal(error))
            is Handled -> "$HANDLED:${sequenceNumber ?: ""}"
            is Answered -> "$ANSWERED:" + Base64.getEncoder().encodeToString(RemoteAvro.encodeAnswer(answer))
        }

    companion object {
        private const val ACCEPTED = "accepted"
        private const val ALREADY_EXISTS = "already-exists"
        private const val NOT_FOUND = "not-found"
        private const val CONFLICT = "conflict"
        private const val DUPLICATE = "duplicate"
        private const val REFUSED = "refused"
        private const val REJECTED = "rejected"
        private const val HANDLED = "handled"
        private const val ANSWERED = "answered"

        /** The reply in [text], which only a processor wrote, so one that can't be read is a bug */
        fun parse(text: String): CommandReply =
            when {
                text == ACCEPTED -> Accepted
                text == ALREADY_EXISTS -> AlreadyExists
                text == NOT_FOUND -> NotFound
                text.startsWith("$CONFLICT:") -> Conflict(text.substringAfter(':').toInt())
                text.startsWith("$DUPLICATE:") -> Duplicate(text.substringAfter(':'))
                text.startsWith("$REFUSED:") -> Refused(text.substringAfter(':'))
                text.startsWith("$REJECTED:") ->
                    Rejected(
                        RemoteAvro.decodeRefusal(Base64.getDecoder().decode(text.substringAfter(':')))
                            .getOrElse { error -> throw IllegalStateException("Unreadable refusal: ${error.reason}") }
                    )
                text.startsWith("$HANDLED:") -> Handled(text.substringAfter(':').takeIf { it.isNotEmpty() }?.toInt())
                text.startsWith("$ANSWERED:") ->
                    Answered(
                        RemoteAvro.decodeAnswer(Base64.getDecoder().decode(text.substringAfter(':')))
                            .getOrElse { error -> throw IllegalStateException("Unreadable answer: ${error.reason}") }
                    )
                else -> throw IllegalStateException("Unreadable reply to a command: $text")
            }
    }
}
