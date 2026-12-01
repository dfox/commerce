package io.dfox.commerce.infrastructure.messaging

/**
 * Which node sweeps for what's due and seeds the shop. A sweep reads lists that span every
 * aggregate, so one node sweeping is enough, and two sweeping at once, as can happen for a moment
 * while the sweeping moves, would only do the work twice.
 */
interface Sweeper {
    /**
     * Says whether this node sweeps. Another takes over if it goes.
     *
     * @return true if this node is the one that sweeps now
     */
    fun sweepsHere(): Boolean
}

/** A node on its own, which sweeps */
object SoleSweeper : Sweeper {
    override fun sweepsHere(): Boolean = true
}
