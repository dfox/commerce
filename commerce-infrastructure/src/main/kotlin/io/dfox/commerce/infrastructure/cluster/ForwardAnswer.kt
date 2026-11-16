package io.dfox.commerce.infrastructure.cluster

/** What came of passing a shopper's or an admin's request to another node, as [HttpRequestForwarder] does */
sealed interface ForwardAnswer {
    /** The node answered with [status], and [body] of [contentType], or no content type for an empty body */
    class Answered(val status: Int, val contentType: String?, val body: ByteArray) : ForwardAnswer

    /** The node couldn't be reached, so it never got the request, and this node can handle it instead */
    data object Unreachable : ForwardAnswer

    /**
     * The request may have reached the node, but its answer didn't come back, such as after a
     * timeout. It may have been done, and adding an item twice adds it twice, so it can't be
     * handled again here.
     */
    data object AnswerLost : ForwardAnswer
}
