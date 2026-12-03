package io.dfox.commerce.domain.sales.shopper

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.CartId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class ShopperTest {

    private val shopperId = ShopperId.random()
    private val firstCart = CartId.random()
    private val secondCart = CartId.random()
    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")
    private val changedAt = Instant.parse("2026-02-01T12:00:00Z")

    private fun newShopper() = Shopper.applyCreate(Shopper.create(shopperId, firstCart, createdAt))

    @Test
    fun `a new shopper has the cart they were made with`() {
        val shopper = newShopper()

        assertEquals(shopperId, shopper.id)
        assertEquals(0, shopper.version)
        assertEquals(firstCart, shopper.cartId)
        assertEquals(createdAt, shopper.updatedAt)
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
            newShopper().applyEvent(Shopper.create(shopperId, secondCart, changedAt))
        }
    }

    @Test
    fun `restore rejects a negative version`() {
        val _ = assertFailsWith<IllegalArgumentException> {
            Shopper.restore(shopperId, version = -1, firstCart, createdAt)
        }
    }

    @Test
    fun `restore keeps what was stored`() {
        val shopper = Shopper.restore(shopperId, version = 3, secondCart, changedAt)

        assertEquals(3, shopper.version)
        assertEquals(secondCart, shopper.cartId)
        assertEquals(changedAt, shopper.updatedAt)
    }
}
