package io.dfox.commerce.domain.sales.shopper

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.time.Instant

/**
 * Someone using the shop, whether they've signed in or not, and the cart they're using. A shopper
 * has one cart at a time, so their cart is found from them rather than from an ID the browser keeps.
 * A shopper who signs in with a cart, to an account that has one, has two for a while: the other
 * waits to be merged into theirs until no checkout holds either.
 *
 * @property id the shopper's ID
 * @property version the sequence number of their latest event
 * @property cartId the cart they're using, which may since have expired
 * @property updatedAt when their latest event happened
 * @property signedIn whether they signed in, rather than being an anonymous shopper
 * @property waiting the carts waiting to be merged into [cartId], oldest first
 */
class Shopper private constructor(
    val id: ShopperId,
    val version: Int,
    val cartId: CartId,
    val updatedAt: Instant,
    val signedIn: Boolean,
    val waiting: List<CartId> = emptyList()
) {
    /** Makes shoppers, from their events or from what a store kept */
    companion object {
        /**
         * Makes a shopper, when they get their first cart.
         *
         * @param id the shopper's ID
         * @param cartId the cart
         * @param createdAt when they got it
         * @param signedIn whether they signed in, so their ID is their account's
         * @return the event that makes them, for the repository to save
         */
        fun create(id: ShopperId, cartId: CartId, createdAt: Instant, signedIn: Boolean): ShopperCreated =
            ShopperCreated(id, createdAt, cartId, signedIn)

        /**
         * Turns a shopper's creation into the shopper.
         *
         * @param event the shopper's creation
         * @return the shopper it makes
         */
        fun applyCreate(event: ShopperCreated): Shopper =
            Shopper(id = event.id, version = 0, cartId = event.cartId, updatedAt = event.createdAt, signedIn = event.signedIn)

        /**
         * Rebuilds a shopper that a store kept, from the properties of the one it saved. Only stores
         * may call this (enforced by SourceRulesTest), since everything else changes a shopper
         * through their events.
         *
         * @param id the shopper's ID
         * @param version the sequence number of their latest event
         * @param cartId the cart they're using
         * @param updatedAt when their latest event happened
         * @param signedIn whether they signed in
         * @param waiting the carts waiting to be merged into theirs
         * @return the shopper
         * @throws IllegalArgumentException if [version] is negative, which only corrupted state
         * could cause
         */
        fun restore(id: ShopperId, version: Int, cartId: CartId, updatedAt: Instant, signedIn: Boolean, waiting: List<CartId>): Shopper {
            if (version < 0) {
                throw IllegalArgumentException("Invalid version: $version")
            }
            return Shopper(id, version, cartId, updatedAt, signedIn, waiting)
        }
    }

    /**
     * Applies one of the shopper's events, which is how they change.
     *
     * @param event the event, which must be the shopper's next
     * @return the shopper after the event
     * @throws IllegalStateException if the event is another shopper's, isn't the next, or is a
     * creation
     */
    fun applyEvent(event: ShopperEvent): Shopper {
        if (event.id != id) {
            throw IllegalStateException(
                "Event belongs to another shopper: " +
                "Shopper: $id, " +
                "Event shopper: ${event.id}"
            )
        }
        if (event !is ShopperCreated && event.sequenceNumber != version + 1) {
            throw IllegalStateException(
                "Invalid sequence number: " +
                "Version: $version, " +
                "SequenceNumber: ${event.sequenceNumber}"
            )
        }
        return when (event) {
            is ShopperCartChanged -> Shopper(id, version = version + 1, cartId = event.cartId, updatedAt = event.createdAt, signedIn, waiting)
            is ShopperCartReceived ->
                if (event.opened) {
                    Shopper(id, version = version + 1, cartId = event.cartId, updatedAt = event.createdAt, signedIn, waiting = waiting + cartId)
                }
                else {
                    Shopper(id, version = version + 1, cartId, updatedAt = event.createdAt, signedIn, waiting = waiting + event.cartId)
                }
            is ShopperCartMerged -> Shopper(id, version = version + 1, cartId, updatedAt = event.createdAt, signedIn, waiting = waiting - event.cartId)
            is ShopperCreated -> throw IllegalStateException("Cannot apply ShopperCreated to an existing shopper")
            // The repository removes a shopper who left, so there's nothing left to apply it to
            is ShopperLeft -> throw IllegalStateException("A shopper who left is removed rather than changed: $id")
        }
    }

    /**
     * Gives the shopper another cart, such as a new one after theirs expired.
     *
     * @param cartId the cart
     * @param at when they got it
     * @return [ShopperCartChanged], or [SameCart] if [cartId] is already theirs
     */
    fun changeCart(cartId: CartId, at: Instant): Result<ShopperEvent, ShopperError> =
        if (cartId == this.cartId) {
            Err(SameCart(cartId))
        }
        else {
            Ok(ShopperCartChanged(id, sequenceNumber = version + 1, createdAt = at, cartId))
        }

    /**
     * Gives the shopper a cart that was another shopper's, as when an anonymous shopper signs in.
     *
     * @param cartId the cart, which has moved to them already
     * @param open whether it's to be their cart now, with the one they had waiting to be merged into
     * it, rather than waiting to be merged into theirs
     * @param at when they got it
     * @return [ShopperCartReceived], or [SameCart] if it's theirs or waiting already
     */
    fun receiveCart(cartId: CartId, open: Boolean, at: Instant): Result<ShopperEvent, ShopperError> =
        if (cartId == this.cartId || cartId in waiting) {
            Err(SameCart(cartId))
        }
        else {
            Ok(ShopperCartReceived(id, sequenceNumber = version + 1, createdAt = at, cartId, opened = open))
        }

    /**
     * Records that a waiting cart was merged into theirs, or has gone, so it no longer waits.
     *
     * @param cartId the cart
     * @param at when it was merged
     * @return [ShopperCartMerged], or [CartNotWaiting] if it wasn't waiting
     */
    fun cartMerged(cartId: CartId, at: Instant): Result<ShopperEvent, ShopperError> =
        if (cartId !in waiting) {
            Err(CartNotWaiting(cartId))
        }
        else {
            Ok(ShopperCartMerged(id, sequenceNumber = version + 1, createdAt = at, cartId))
        }

    /**
     * Says whether the shopper is an anonymous one who has gone unchanged for as long as a cart
     * lasts unchanged, [Cart.EXPIRES_AFTER]. An anonymous shopper only changes when they get a new
     * cart, so one whose cart has expired is always due.
     *
     * @param at the time to judge them by
     * @return true if they're anonymous and [at] is on or after [updatedAt] plus [Cart.EXPIRES_AFTER]
     */
    fun isDueAt(at: Instant): Boolean = !signedIn && at >= updatedAt + Cart.EXPIRES_AFTER

    /**
     * Removes an anonymous shopper whose cart has gone, as when it expires or moves to the account
     * they signed in to, since nothing will find them again.
     *
     * @param cartId the cart that went
     * @param at when it went
     * @return [ShopperLeft], or [ShopperSignedIn] for a signed-in shopper, who's kept, or
     * [NotTheirCart] if their cart is another now
     */
    fun leave(cartId: CartId, at: Instant): Result<ShopperEvent, ShopperError> =
        when {
            signedIn -> Err(ShopperSignedIn(id))
            cartId != this.cartId -> Err(NotTheirCart(cartId))
            else -> Ok(ShopperLeft(id, sequenceNumber = version + 1, createdAt = at, cartId))
        }
}
