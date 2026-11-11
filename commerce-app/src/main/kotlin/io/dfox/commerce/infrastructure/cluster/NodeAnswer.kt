package io.dfox.commerce.infrastructure.cluster

/** What this node answers a request from another, which its transport carries back */
sealed interface NodeAnswer {
    /** It did what was asked, and [body] says what came of it, if anything */
    class Done(val body: ByteArray = ByteArray(0)) : NodeAnswer

    /** It refused, as an error that [body] holds */
    class Refused(val body: ByteArray) : NodeAnswer

    /** It doesn't own the stream the request was about, such as one that has just moved */
    data object NotOwner : NodeAnswer
}
