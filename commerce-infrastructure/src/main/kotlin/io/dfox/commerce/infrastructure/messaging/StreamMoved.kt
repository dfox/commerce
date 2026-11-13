package io.dfox.commerce.infrastructure.messaging

/**
 * A save's event reached its topic, but its stream moved to another node before this one could
 * project it, so this node can't tell whether the event counts. The new owner projects it if it
 * does. Trying the save again sends it to the new owner, which finds the event if it counted.
 * It's thrown rather than returned, since the caller can't have caused it, but a caller that
 * knows its save can be tried again, such as the seed, can catch it.
 */
class StreamMoved(val log: String, val stream: String) :
    IllegalStateException("$stream of $log moved to another node before its save was projected")
