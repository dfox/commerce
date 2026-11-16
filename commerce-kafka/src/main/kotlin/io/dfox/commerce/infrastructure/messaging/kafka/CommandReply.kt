package io.dfox.commerce.infrastructure.messaging.kafka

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

    fun encoded(): String =
        when (this) {
            Accepted -> ACCEPTED
            AlreadyExists -> ALREADY_EXISTS
            NotFound -> NOT_FOUND
            is Conflict -> "$CONFLICT:$current"
            is Duplicate -> "$DUPLICATE:$key"
            is Refused -> "$REFUSED:$reason"
        }

    companion object {
        private const val ACCEPTED = "accepted"
        private const val ALREADY_EXISTS = "already-exists"
        private const val NOT_FOUND = "not-found"
        private const val CONFLICT = "conflict"
        private const val DUPLICATE = "duplicate"
        private const val REFUSED = "refused"

        /** The reply in [text], which only a processor wrote, so one that can't be read is a bug */
        fun parse(text: String): CommandReply =
            when {
                text == ACCEPTED -> Accepted
                text == ALREADY_EXISTS -> AlreadyExists
                text == NOT_FOUND -> NotFound
                text.startsWith("$CONFLICT:") -> Conflict(text.substringAfter(':').toInt())
                text.startsWith("$DUPLICATE:") -> Duplicate(text.substringAfter(':'))
                text.startsWith("$REFUSED:") -> Refused(text.substringAfter(':'))
                else -> throw IllegalStateException("Unreadable reply to a command: $text")
            }
    }
}
