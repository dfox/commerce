package io.dfox.commerce.domain.sales.shopper

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant

class ShopperTest {

    private val shopperId = ShopperId.random()
    private val firstCart = CartId.random()
    private val secondCart = CartId.random()
    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")
    private val changedAt = Instant.parse("2026-02-01T12:00:00Z")

    private fun newShopper() = Shopper.applyCreate(Shopper.create(shopperId, firstCart, createdAt, signedIn = false))

    @Test
    fun `a new shopper has the cart they were made with`() {
        val shopper = newShopper()

        assertEquals(shopperId, shopper.id)
        assertEquals(0, shopper.version)
        assertEquals(firstCart, shopper.cartId)
        assertEquals(createdAt, shopper.updatedAt)
    }

    @Test
    fun `a shopper made for an account says they signed in, and keeps saying so`() {
        val signedIn = Shopper.applyCreate(Shopper.create(shopperId, firstCart, createdAt, signedIn = true))

        assertEquals(listOf(false, true), listOf(newShopper(), signedIn).map { it.signedIn })
        assertEquals(true, signedIn.applyEvent(signedIn.changeCart(secondCart, changedAt).unwrap()).signedIn)
    }

    @Test
    fun `an anonymous shopper is due once they've gone unchanged as long as a cart lasts, and a signed-in one never is`() {
        val expiresAt = createdAt + Cart.EXPIRES_AFTER
        val signedIn = Shopper.applyCreate(Shopper.create(shopperId, firstCart, createdAt, signedIn = true))

        assertEquals(listOf(false, true), listOf(expiresAt - 1.nanoseconds, expiresAt).map { newShopper().isDueAt(it) })
        assertEquals(false, signedIn.isDueAt(expiresAt))
    }

    @Test
    fun `an anonymous shopper whose cart has gone leaves`() {
        assertEquals(
            ShopperLeft(shopperId, sequenceNumber = 1, createdAt = changedAt, firstCart),
            newShopper().leave(firstCart, changedAt).unwrap()
        )
    }

    @Test
    fun `a signed-in shopper is kept, and a shopper whose cart is another now stays`() {
        val signedIn = Shopper.applyCreate(Shopper.create(shopperId, firstCart, createdAt, signedIn = true))

        assertEquals(ShopperSignedIn(shopperId), signedIn.leave(firstCart, changedAt).getError())
        assertEquals(NotTheirCart(secondCart), newShopper().leave(secondCart, changedAt).getError())
    }

    @Test
    fun `a shopper who left is removed rather than changed`() {
        val shopper = newShopper()

        val _ = assertFailsWith<IllegalStateException> { shopper.applyEvent(shopper.leave(firstCart, changedAt).unwrap()) }
    }

    @Test
    fun `changing the cart gives the shopper the new one`() {
        val shopper = newShopper()

        val event = shopper.changeCart(secondCart, changedAt).unwrap()
        val changed = shopper.applyEvent(event)

        assertEquals(ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = changedAt, secondCart), event)
        assertEquals(secondCart, changed.cartId)
        assertEquals(1, changed.version)
        assertEquals(changedAt, changed.updatedAt)
    }

    @Test
    fun `changing to the cart the shopper already has is refused`() {
        assertEquals(SameCart(firstCart), newShopper().changeCart(firstCart, changedAt).getError())
    }

    @Test
    fun `apply event rejects another shopper's event`() {
        val other = ShopperCartChanged(ShopperId.random(), sequenceNumber = 1, createdAt = changedAt, secondCart)

        val _ = assertFailsWith<IllegalStateException> { newShopper().applyEvent(other) }
    }

    @Test
    fun `apply event rejects an event that isn't the next`() {
        val skipped = ShopperCartChanged(shopperId, sequenceNumber = 2, createdAt = changedAt, secondCart)

        val _ = assertFailsWith<IllegalStateException> { newShopper().applyEvent(skipped) }
    }

    @Test
    fun `apply event rejects a second creation`() {
        val _ = assertFailsWith<IllegalStateException> {
            newShopper().applyEvent(Shopper.create(shopperId, secondCart, changedAt, signedIn = false))
        }
    }

    @Test
    fun `restore rejects a negative version`() {
        val _ = assertFailsWith<IllegalArgumentException> {
            Shopper.restore(shopperId, version = -1, firstCart, createdAt, signedIn = false, waiting = emptyList())
        }
    }

    @Test
    fun `restore keeps what was stored`() {
        val shopper = Shopper.restore(shopperId, version = 3, secondCart, changedAt, signedIn = false, waiting = listOf(firstCart))

        assertEquals(3, shopper.version)
        assertEquals(listOf(firstCart), shopper.waiting)
        assertEquals(secondCart, shopper.cartId)
        assertEquals(changedAt, shopper.updatedAt)
    }

    @Test
    fun `a cart received to wait is merged into theirs later, and a cart received open makes theirs wait`() {
        val third = CartId.random()
        val waiting = newShopper().let { it.applyEvent(it.receiveCart(secondCart, open = false, changedAt).unwrap()) }
        val opened = waiting.applyEvent(waiting.receiveCart(third, open = true, changedAt).unwrap())

        assertEquals(firstCart, waiting.cartId)
        assertEquals(listOf(secondCart), waiting.waiting)
        assertEquals(third, opened.cartId)
        assertEquals(listOf(secondCart, firstCart), opened.waiting)
        assertEquals(ShopperCartReceived(shopperId, sequenceNumber = 2, createdAt = changedAt, third, opened = true), waiting.receiveCart(third, open = true, changedAt).unwrap())
    }

    @Test
    fun `a cart the shopper has, or that waits already, is refused`() {
        val waiting = newShopper().let { it.applyEvent(it.receiveCart(secondCart, open = false, changedAt).unwrap()) }

        assertEquals(SameCart(firstCart), waiting.receiveCart(firstCart, open = false, changedAt).getError())
        assertEquals(SameCart(secondCart), waiting.receiveCart(secondCart, open = true, changedAt).getError())
    }

    @Test
    fun `a merged cart no longer waits, and only a waiting one can be merged`() {
        val waiting = newShopper().let { it.applyEvent(it.receiveCart(secondCart, open = false, changedAt).unwrap()) }

        val event = waiting.cartMerged(secondCart, changedAt).unwrap()

        assertEquals(ShopperCartMerged(shopperId, sequenceNumber = 2, createdAt = changedAt, secondCart), event)
        assertEquals(emptyList(), waiting.applyEvent(event).waiting)
        assertEquals(CartNotWaiting(firstCart), waiting.cartMerged(firstCart, changedAt).getError())
    }

    @Test
    fun `changing the cart keeps the carts that wait`() {
        val waiting = newShopper().let { it.applyEvent(it.receiveCart(secondCart, open = false, changedAt).unwrap()) }

        val changed = waiting.applyEvent(waiting.changeCart(secondCart, changedAt).unwrap())

        assertEquals(secondCart, changed.cartId)
        assertEquals(listOf(secondCart), changed.waiting)
    }
}
