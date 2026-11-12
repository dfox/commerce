package io.dfox.commerce.infrastructure.messaging

/**
 * What a reader of one stream knows of who may write it, as it reads the stream in order: the
 * latest [epoch] that a claim marker, or a record it delivered, carried. A node that takes a
 * stream over claims it with a later epoch than any before, and writes a claim marker before
 * anything else, so a record written with an earlier epoch after that comes from a node that had
 * lost the stream without knowing, and is left out. A record written by something that never
 * claims a stream, such as a report of what a service did, is never fenced, so it's always
 * delivered. A reader starting part way through a stream starts from the epoch its position carries.
 */
class StreamEpoch(epoch: Long) {
    var epoch: Long = epoch
        private set

    /** Takes in a claim marker carrying [claimed] */
    fun claim(claimed: Long) {
        epoch = maxOf(epoch, claimed)
    }

    /** Whether a record written with [written] is delivered, taking its epoch in if it is */
    fun admits(written: Long): Boolean {
        if (written == EventLog.UNFENCED) {
            return true
        }
        if (written < epoch) {
            return false
        }
        epoch = written
        return true
    }
}
