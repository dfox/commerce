package io.dfox.commerce.domain.sales.shopper

import kotlin.time.Instant

/**
 * A shopper's place in the order shoppers last changed, longest ago first, which a page of shoppers
 * starts after. Two can change at the same moment, so the ID breaks the tie, which keeps every
 * shopper's place distinct.
 *
 * @property updatedAt when the shopper last changed
 * @property shopperId the shopper
 */
data class ShopperCursor(val updatedAt: Instant, val shopperId: ShopperId) {

    /** Makes a cursor from a shopper */
    companion object {
        /**
         * Finds a shopper's place in the order.
         *
         * @param shopper the shopper
         * @return the place of [shopper], as they are now
         */
        fun of(shopper: Shopper): ShopperCursor = ShopperCursor(shopper.updatedAt, shopper.id)
    }
}
