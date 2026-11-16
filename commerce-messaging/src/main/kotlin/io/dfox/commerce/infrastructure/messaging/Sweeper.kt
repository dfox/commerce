package io.dfox.commerce.infrastructure.messaging

/**
 * Which node sweeps for what's due and seeds the shop. A sweep reads lists that span every
 * aggregate, so one node sweeping is enough, and two sweeping at once would only do the work
 * twice. Seeding receives each product's first stock, which two nodes doing at once would double.
 */
interface Sweeper {
    /** Whether this node is the one that sweeps now. Another takes over if it goes. */
    fun sweepsHere(): Boolean
}

/** A node on its own, which sweeps */
object SoleSweeper : Sweeper {
    override fun sweepsHere(): Boolean = true
}
