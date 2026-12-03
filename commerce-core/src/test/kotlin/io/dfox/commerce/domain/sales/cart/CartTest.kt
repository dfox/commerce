package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.shopper.ShopperId
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

class CartTest {

    private val cartId = CartId.random()
    private val owner = ShopperId.random()
    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")
    private val addedAt = Instant.parse("2026-01-02T12:00:00Z")
    private val updatedAt = Instant.parse("2026-01-03T12:00:00Z")

    private fun emptyCart() = Cart.applyCreate(cartId, owner, createdAt)

    /** Gives the cart a [command] that must succeed, and applies its event */
    private fun Cart.change(command: (Cart) -> Result<CartEvent, CartError>): Cart = applyEvent(command(this).unwrap())

    // Version 2, holding 1 of productA and 2 of productB
    private fun cartWithTwoItems() = emptyCart()
        .change {
            it.addItem(
                productId = productA,
                productVersion = 0,
                quantity = 1,
                updatedAt = addedAt
            )
        }
        .change {
            it.addItem(
                productId = productB,
                productVersion = 0,
                quantity = 2,
                updatedAt = addedAt
            )
        }

    private fun itemAdded(sequenceNumber: Int) =
        CartItemAdded(
            id = cartId,
            sequenceNumber,
            createdAt = addedAt,
            productId = productA,
            productVersion = 0,
            quantity = 1
        )

    @Test
    fun `product IDs has each product in the cart`() {
        assertEquals(emptySet(), emptyCart().productIds)
        assertEquals(setOf(productA, productB), cartWithTwoItems().productIds)
    }

    @Test
    fun `cart checked out empties cart and increments version`() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId).let { it.applyEvent(assertNotNull(it.heldBy(checkoutId)).checkOut(updatedAt)) }

        assertEquals(4, cart.version)
        assertEquals(0, cart.size())
        assertNull(cart.checkoutId)
    }

    private fun checkingOut(checkoutId: CheckoutId) =
        cartWithTwoItems().change { it.startCheckout(checkoutId, updatedAt) }

    @Test
    fun `a checkout holds the cart so its items cannot change`() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId)
        val expected = CheckoutInProgress(checkoutId)

        assertEquals(3, cart.version)
        assertEquals(checkoutId, cart.checkoutId)
        assertEquals(
            expected,
            cart.addItem(
                productId = productA,
                productVersion = 0,
                quantity = 1,
                updatedAt
            ).getError()
        )
        assertEquals(expected, cart.updateQuantity(productA, 1, updatedAt).getError())
        assertEquals(expected, cart.removeItem(productA, updatedAt).getError())
        assertEquals(expected, cart.changeProductVersion(productA, 1, updatedAt).getError())
        assertEquals(expected, cart.startCheckout(CheckoutId.random(), updatedAt).getError())
    }

    @Test
    fun `ending the checkout lets the cart change again`() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId)
            .let { it.applyEvent(assertNotNull(it.heldBy(checkoutId)).endCheckout(updatedAt)) }

        assertNull(cart.checkoutId)
        assertEquals(2, cart.size())
        assertEquals(5, cart.change {
            it.addItem(
                productId = productA,
                productVersion = 0,
                quantity = 1,
                updatedAt
            )
        }.version)
    }

    @Test
    fun `only the holding checkout can end or buy the cart`() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId)

        assertNull(cart.heldBy(CheckoutId.random()))
        assertNull(cartWithTwoItems().heldBy(checkoutId))
        assertNull(cartWithTwoItems().heldCheckout)
        assertEquals(checkoutId, cart.heldBy(checkoutId)?.checkoutId)
        assertEquals(checkoutId, cart.heldCheckout?.checkoutId)
    }

    @Test
    fun `the holding checkout ends or buys the cart at its next version`() {
        val checkoutId = CheckoutId.random()
        val held = assertNotNull(checkingOut(checkoutId).heldBy(checkoutId))

        assertEquals(
            CartCheckoutEnded(
                id = cartId,
                sequenceNumber = 4,
                createdAt = updatedAt,
                checkoutId
            ),
            held.endCheckout(updatedAt)
        )
        assertEquals(
            CartCheckedOut(
                id = cartId,
                sequenceNumber = 4,
                createdAt = updatedAt,
                checkoutId
            ),
            held.checkOut(updatedAt)
        )
    }

    @Test
    fun `checkout events that do not match the cart are rejected`() {
        val other = CheckoutId.random()
        val held = checkingOut(CheckoutId.random())

        assertFailsWith<IllegalStateException> { held.applyEvent(
            CartCheckoutStarted(
                id = cartId,
                sequenceNumber = 4,
                createdAt = updatedAt,
                checkoutId = other
            )
        ) }
        assertFailsWith<IllegalStateException> { held.applyEvent(
            CartCheckoutEnded(
                id = cartId,
                sequenceNumber = 4,
                createdAt = updatedAt,
                checkoutId = other
            )
        ) }
        assertFailsWith<IllegalStateException> { held.applyEvent(
            CartCheckedOut(
                id = cartId,
                sequenceNumber = 4,
                createdAt = updatedAt,
                checkoutId = other
            )
        ) }
        assertFailsWith<IllegalStateException> { cartWithTwoItems().applyEvent(
            CartCheckedOut(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                checkoutId = other
            )
        ) }
    }

    @Test
    fun `cart checked out rejects unexpected sequence number`() {
        listOf(2, 4).forEach { sequenceNumber ->
            assertFailsWith<IllegalStateException> {
                cartWithTwoItems().applyEvent(
                    CartCheckedOut(
                        id = cartId,
                        sequenceNumber,
                        createdAt = updatedAt,
                        checkoutId = CheckoutId.random()
                    )
                )
            }
        }
    }

    @Test
    fun `cart can be reused after checkout`() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId)
            .let { it.applyEvent(assertNotNull(it.heldBy(checkoutId)).checkOut(updatedAt)) }
            .change {
                it.addItem(
                    productId = productA,
                    productVersion = 0,
                    quantity = 4,
                    updatedAt
                )
            }

        assertEquals(5, cart.version)
        assertEquals(4, cart.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun `create returns cart created event`() {
        val event = Cart.create(cartId, owner, createdAt)

        assertEquals(cartId, event.id)
        assertEquals(owner, event.owner)
        assertEquals(0, event.sequenceNumber)
        assertEquals(createdAt, event.createdAt)
    }

    @Test
    fun `apply create from event returns empty cart`() {
        val cart = Cart.applyCreate(CartCreated(cartId, owner, createdAt))

        assertEquals(cartId, cart.id)
        assertEquals(owner, cart.owner)
        assertEquals(0, cart.version)
        assertEquals(0, cart.size())
    }

    @Test
    fun `apply create from ID returns empty cart`() {
        val cart = Cart.applyCreate(cartId, owner, createdAt)

        assertEquals(cartId, cart.id)
        assertEquals(0, cart.version)
        assertEquals(0, cart.size())
    }

    @Test
    fun `apply event rejects sequence number ahead of next version`() {
        val error = assertFailsWith<IllegalStateException> {
            emptyCart().applyEvent(itemAdded(2))
        }

        assertEquals(
            "Invalid sequence number: Version: 0, SequenceNumber: 2",
            error.message
        )
    }

    @Test
    fun `apply event rejects sequence number equal to current version`() {
        val error = assertFailsWith<IllegalStateException> {
            cartWithTwoItems().applyEvent(itemAdded(2))
        }

        assertEquals(
            "Invalid sequence number: Version: 2, SequenceNumber: 2",
            error.message
        )
    }

    @Test
    fun `apply event rejects sequence number behind current version`() {
        val error = assertFailsWith<IllegalStateException> {
            cartWithTwoItems().applyEvent(itemAdded(1))
        }

        assertEquals(
            "Invalid sequence number: Version: 2, SequenceNumber: 1",
            error.message
        )
    }

    @Test
    fun `apply event rejects cart created`() {
        val event: CartEvent = Cart.create(cartId, owner, createdAt)

        val error = assertFailsWith<IllegalStateException> {
            emptyCart().applyEvent(event)
        }

        assertEquals("Cannot apply CartCreated to existing cart", error.message)
    }

    @Test
    fun `apply event does not change original cart`() {
        val cart = cartWithTwoItems()

        val _ = cart.applyEvent(
            CartItemRemoved(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productA
            )
        )

        assertEquals(2, cart.version)
        assertEquals(2, cart.size())
        assertNotNull(cart.findItemByProductId(productA))
    }

    @Test
    fun `cart item added appends item`() {
        val cart = emptyCart()
            .change {
                it.addItem(
                    productId = productA,
                    productVersion = 0,
                    quantity = 1,
                    updatedAt = addedAt
                )
            }
        val existing = cart.findItemByProductId(productA)

        val result = cart.applyEvent(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 2,
                createdAt = updatedAt,
                productId = productB,
                productVersion = 0,
                quantity = 3
            )
        )

        assertEquals(cartId, result.id)
        assertEquals(2, result.version)
        assertEquals(listOf(productA, productB), result.items.map { it.productId })
        assertSame(existing, result.findItemByProductId(productA))

        val added = assertNotNull(result.findItemByProductId(productB))
        assertEquals(3, added.quantity)
        assertEquals(updatedAt, added.updatedAt)
    }

    @Test
    fun `cart item removed removes only matching item`() {
        val cart = cartWithTwoItems()
        val remaining = cart.findItemByProductId(productB)

        val result = cart.applyEvent(
            CartItemRemoved(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productA
            )
        )

        assertEquals(cartId, result.id)
        assertEquals(3, result.version)
        assertEquals(1, result.size())
        assertNull(result.findItemByProductId(productA))
        assertSame(remaining, result.findItemByProductId(productB))
    }

    @Test
    fun `cart item removed rejects unknown product`() {
        val unknownProduct = ProductId.random()

        val error = assertFailsWith<IllegalStateException> {
            cartWithTwoItems().applyEvent(
                CartItemRemoved(
                    id = cartId,
                    sequenceNumber = 3,
                    createdAt = updatedAt,
                    productId = unknownProduct
                )
            )
        }

        assertEquals("Item not in cart: $unknownProduct", error.message)
    }

    @Test
    fun `cart item quantity updated changes only matching item`() {
        val cart = cartWithTwoItems()
        val untouched = cart.findItemByProductId(productB)

        val result = cart.applyEvent(
            CartItemQuantityUpdated(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productA,
                quantity = 5
            )
        )

        assertEquals(cartId, result.id)
        assertEquals(3, result.version)
        assertEquals(2, result.size())
        assertSame(untouched, result.findItemByProductId(productB))

        val updated = assertNotNull(result.findItemByProductId(productA))
        assertEquals(5, updated.quantity)
        assertEquals(updatedAt, updated.updatedAt)
    }

    @Test
    fun `cart item quantity updated rejects unknown product`() {
        val unknownProduct = ProductId.random()

        val error = assertFailsWith<IllegalStateException> {
            cartWithTwoItems().applyEvent(
                CartItemQuantityUpdated(
                    id = cartId,
                    sequenceNumber = 3,
                    createdAt = updatedAt,
                    productId = unknownProduct,
                    quantity = 5
                )
            )
        }

        assertEquals("Item not in cart: $unknownProduct", error.message)
    }

    @Test
    fun `cart item quantity updated keeps item position`() {
        val result = cartWithTwoItems().applyEvent(
            CartItemQuantityUpdated(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productA,
                quantity = 5
            )
        )

        assertEquals(listOf(productA, productB), result.items.map { it.productId })
    }

    @Test
    fun `find item by product ID returns matching item`() {
        val item = assertNotNull(cartWithTwoItems().findItemByProductId(productB))

        assertEquals(productB, item.productId)
        assertEquals(2, item.quantity)
        assertEquals(addedAt, item.updatedAt)
    }

    @Test
    fun `find item by product ID returns null when missing`() {
        assertNull(cartWithTwoItems().findItemByProductId(ProductId.random()))
    }

    @Test
    fun `size counts distinct items not quantities`() {
        assertEquals(0, emptyCart().size())
        assertEquals(2, cartWithTwoItems().size())
    }

    @Test
    fun `add item for new product returns cart item added`() {
        val event = emptyCart().addItem(
            productId = productA,
            productVersion = 0,
            quantity = 3,
            updatedAt = addedAt
        ).unwrap()

        assertEquals(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 1,
                createdAt = addedAt,
                productId = productA,
                productVersion = 0,
                quantity = 3
            ),
            event
        )
    }

    @Test
    fun `add item for different product keeps existing items`() {
        val cart = emptyCart().change {
            it.addItem(
                productId = productA,
                productVersion = 0,
                quantity = 1,
                updatedAt = addedAt
            )
        }

        val event = cart.addItem(
            productId = productB,
            productVersion = 0,
            quantity = 2,
            updatedAt
        ).unwrap()

        assertEquals(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 2,
                createdAt = updatedAt,
                productId = productB,
                productVersion = 0,
                quantity = 2
            ),
            event
        )

        val result = cart.applyEvent(event)

        assertEquals(2, result.size())
        assertEquals(1, result.findItemByProductId(productA)?.quantity)
        assertEquals(2, result.findItemByProductId(productB)?.quantity)
    }

    @Test
    fun `add item for existing product returns summed quantity`() {
        val cart = cartWithTwoItems()

        val event = cart.addItem(
            productId = productB,
            productVersion = 0,
            quantity = 4,
            updatedAt
        ).unwrap()

        assertEquals(
            CartItemQuantityUpdated(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productB,
                quantity = 6
            ),
            event
        )

        val result = cart.applyEvent(event)

        assertEquals(2, result.size())
        assertEquals(6, result.findItemByProductId(productB)?.quantity)
    }

    @Test
    fun `add item rejects zero and negative quantities`() {
        val cart = cartWithTwoItems()

        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val result = cart.addItem(
                productId = productA,
                productVersion = 0,
                quantity,
                updatedAt
            )

            assertEquals(InvalidQuantity(quantity), result.getError())
        }
    }

    @Test
    fun `apply event rejects event for another cart`() {
        val otherCart = CartId.random()

        val error = assertFailsWith<IllegalStateException> {
            emptyCart().applyEvent(
                CartItemAdded(
                    id = otherCart,
                    sequenceNumber = 1,
                    createdAt = addedAt,
                    productId = productA,
                    productVersion = 0,
                    quantity = 1
                )
            )
        }

        assertEquals(
            "Event belongs to another cart: Cart: $cartId, Event cart: $otherCart",
            error.message
        )
    }

    @Test
    fun `cart item added rejects product already in cart`() {
        val error = assertFailsWith<IllegalStateException> {
            cartWithTwoItems().applyEvent(
                CartItemAdded(
                    id = cartId,
                    sequenceNumber = 3,
                    createdAt = updatedAt,
                    productId = productA,
                    productVersion = 0,
                    quantity = 1
                )
            )
        }

        assertEquals("Item already in cart: $productA", error.message)
    }

    @Test
    fun `cart item added rejects zero and negative quantities`() {
        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val error = assertFailsWith<IllegalStateException> {
                emptyCart().applyEvent(
                    CartItemAdded(
                        id = cartId,
                        sequenceNumber = 1,
                        createdAt = addedAt,
                        productId = productA,
                        productVersion = 0,
                        quantity
                    )
                )
            }
            assertEquals("Invalid quantity: $quantity", error.message)
        }
    }

    @Test
    fun `cart item quantity updated rejects zero and negative quantities`() {
        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val error = assertFailsWith<IllegalStateException> {
                cartWithTwoItems().applyEvent(
                    CartItemQuantityUpdated(
                        id = cartId,
                        sequenceNumber = 3,
                        createdAt = updatedAt,
                        productId = productA,
                        quantity
                    )
                )
            }
            assertEquals("Invalid quantity: $quantity", error.message)
        }
    }

    @Test
    fun `add item does not change cart`() {
        val cart = cartWithTwoItems()

        val _ = cart.addItem(
            productId = productA,
            productVersion = 0,
            quantity = 10,
            updatedAt
        )

        assertEquals(2, cart.version)
        assertEquals(1, cart.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun `add item rejects sum above max quantity`() {
        val result = cartWithTwoItems().addItem(
            productId = productA,
            productVersion = 0,
            quantity = Cart.MAX_QUANTITY,
            updatedAt
        )

        assertEquals(
            QuantityLimitExceeded(productA, 1, Cart.MAX_QUANTITY),
            result.getError()
        )
    }

    @Test
    fun `add item allows sum up to max quantity`() {
        val event = cartWithTwoItems().addItem(
            productId = productA,
            productVersion = 0,
            quantity = Cart.MAX_QUANTITY - 1,
            updatedAt
        ).unwrap()

        assertEquals(
            CartItemQuantityUpdated(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productA,
                quantity = Cart.MAX_QUANTITY
            ),
            event
        )
    }

    @Test
    fun `add item after remove returns cart item added with new quantity`() {
        val cart = cartWithTwoItems()
            .change { it.removeItem(productA, updatedAt) }

        val event = cart.addItem(
            productId = productA,
            productVersion = 0,
            quantity = 7,
            updatedAt
        ).unwrap()

        assertEquals(
            CartItemAdded(
                id = cartId,
                sequenceNumber = 4,
                createdAt = updatedAt,
                productId = productA,
                productVersion = 0,
                quantity = 7
            ),
            event
        )
        assertEquals(7, cart.applyEvent(event).findItemByProductId(productA)?.quantity)
    }

    @Test
    fun `update quantity returns cart item quantity updated`() {
        val event = cartWithTwoItems().updateQuantity(productB, 9, updatedAt).unwrap()

        assertEquals(
            CartItemQuantityUpdated(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productB,
                quantity = 9
            ),
            event
        )
    }

    @Test
    fun `update quantity rejects zero and negative quantities`() {
        val cart = cartWithTwoItems()

        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val result = cart.updateQuantity(productA, quantity, updatedAt)

            assertEquals(InvalidQuantity(quantity), result.getError())
        }
    }

    @Test
    fun `update quantity rejects unknown product`() {
        val unknownProduct = ProductId.random()

        val result = cartWithTwoItems().updateQuantity(unknownProduct, 1, updatedAt)

        assertEquals(ItemNotInCart(unknownProduct), result.getError())
    }

    @Test
    fun `remove item returns cart item removed`() {
        val event = cartWithTwoItems().removeItem(productA, updatedAt).unwrap()

        assertEquals(
            CartItemRemoved(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productA
            ),
            event
        )
    }

    @Test
    fun `remove item rejects unknown product`() {
        val unknownProduct = ProductId.random()

        val result = cartWithTwoItems().removeItem(unknownProduct, updatedAt)

        assertEquals(ItemNotInCart(unknownProduct), result.getError())
    }

    @Test
    fun `cart item rejects zero and negative quantities`() {
        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val error = assertFailsWith<IllegalArgumentException> {
                Cart.CartItem.create(
                    productId = productA,
                    productVersion = 0,
                    quantity,
                    updatedAt
                )
            }
            assertEquals("Invalid quantity: $quantity", error.message)
        }
    }

    @Test
    fun `replaying events rebuilds same cart`() {
        val added = emptyCart().addItem(
            productId = productA,
            productVersion = 0,
            quantity = 1,
            updatedAt = addedAt
        ).unwrap()
        val afterAdded = emptyCart().applyEvent(added)
        val addedOther = afterAdded.addItem(
            productId = productB,
            productVersion = 0,
            quantity = 2,
            updatedAt = addedAt
        ).unwrap()
        val afterOther = afterAdded.applyEvent(addedOther)
        val updated = afterOther.addItem(
            productId = productA,
            productVersion = 0,
            quantity = 4,
            updatedAt
        ).unwrap()
        val afterUpdated = afterOther.applyEvent(updated)
        val removed = afterUpdated.removeItem(productB, updatedAt).unwrap()
        val live = afterUpdated.applyEvent(removed)

        val replayed = listOf(added, addedOther, updated, removed)
            .fold(emptyCart()) { cart, event -> cart.applyEvent(event) }

        assertEquals(live.id, replayed.id)
        assertEquals(live.version, replayed.version)
        assertEquals(
            live.items.map { Triple(it.productId, it.quantity, it.updatedAt) },
            replayed.items.map { Triple(it.productId, it.quantity, it.updatedAt) }
        )
    }

    @Test
    fun `a quantity change keeps the product version from when it was added`() {
        val added = emptyCart().change {
            it.addItem(
                productId = productA,
                productVersion = 3,
                quantity = 1,
                updatedAt = addedAt
            )
        }
        val increased = added.change {
            it.addItem(
                productId = productA,
                productVersion = 5,
                quantity = 1,
                updatedAt
            )
        }
        val updated = increased.change { it.updateQuantity(productA, 4, updatedAt) }

        assertEquals(3, added.findItemByProductId(productA)?.productVersion)
        assertEquals(3, increased.findItemByProductId(productA)?.productVersion)
        assertEquals(3, updated.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun `adding an item again after removing it records the new version`() {
        val cart = emptyCart()
            .change {
                it.addItem(
                    productId = productA,
                    productVersion = 3,
                    quantity = 1,
                    updatedAt = addedAt
                )
            }
            .change { it.removeItem(productA, updatedAt) }
            .change {
                it.addItem(
                    productId = productA,
                    productVersion = 5,
                    quantity = 1,
                    updatedAt
                )
            }

        assertEquals(5, cart.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun `changing the product version records it and keeps the quantity`() {
        val event = cartWithTwoItems().changeProductVersion(productB, 4, updatedAt).unwrap()
        val cart = cartWithTwoItems().applyEvent(event)

        assertEquals(
            CartItemProductVersionChanged(
                id = cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                productId = productB,
                productVersion = 4
            ),
            event
        )
        assertEquals(3, cart.version)
        val item = assertNotNull(cart.findItemByProductId(productB))
        assertEquals(4, item.productVersion)
        assertEquals(2, item.quantity)
        assertEquals(updatedAt, item.updatedAt)
        assertEquals(0, cart.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun `changing the product version rejects a product not in the cart`() {
        val unknown = ProductId.random()

        assertEquals(ItemNotInCart(unknown), cartWithTwoItems().changeProductVersion(unknown, 1, updatedAt).getError())
    }

    @Test
    fun `changing the product version rejects a version that is not newer`() {
        val cart = cartWithTwoItems().change { it.changeProductVersion(productA, 2, updatedAt) }

        assertEquals(ProductVersionNotNewer(productA, 2, 2), cart.changeProductVersion(productA, 2, updatedAt).getError())
        assertEquals(ProductVersionNotNewer(productA, 2, 1), cart.changeProductVersion(productA, 1, updatedAt).getError())
    }

    @Test
    fun `cart item product version changed rejects a version that is not newer`() {
        val cart = cartWithTwoItems()

        assertFailsWith<IllegalStateException> {
            cart.applyEvent(
                CartItemProductVersionChanged(
                    id = cartId,
                    sequenceNumber = 3,
                    createdAt = updatedAt,
                    productId = productA,
                    productVersion = 0
                )
            )
        }
    }

    @Test
    fun `cart item product version changed rejects unknown product`() {
        val cart = cartWithTwoItems()

        assertFailsWith<IllegalStateException> {
            cart.applyEvent(
                CartItemProductVersionChanged(
                    id = cartId,
                    sequenceNumber = 3,
                    createdAt = updatedAt,
                    productId = ProductId.random(),
                    productVersion = 1
                )
            )
        }
    }

    @Test
    fun `a quantity change keeps the changed product version`() {
        val cart = cartWithTwoItems()
            .change { it.changeProductVersion(productA, 2, updatedAt) }
            .change { it.updateQuantity(productA, 3, updatedAt) }

        assertEquals(2, cart.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun `each event moves when the cart was last changed`() {
        assertEquals(createdAt, emptyCart().updatedAt)
        assertEquals(addedAt, cartWithTwoItems().updatedAt)
    }

    @Test
    fun `a cart expires once it has gone unchanged for long enough`() {
        val cart = cartWithTwoItems()
        val at = addedAt + Cart.EXPIRES_AFTER

        assertEquals(Ok(CartExpired(cartId, sequenceNumber = 3, createdAt = at)), cart.expire(at))
    }

    @Test
    fun `a cart changed recently cannot expire`() {
        val cart = cartWithTwoItems()
        val at = addedAt + Cart.EXPIRES_AFTER - 1.seconds

        assertEquals(CartNotExpired(cartId, expiresAt = addedAt + Cart.EXPIRES_AFTER), cart.expire(at).getError())
    }

    @Test
    fun `a cart held by a checkout cannot expire`() {
        val checkoutId = CheckoutId.random()
        val at = updatedAt + Cart.EXPIRES_AFTER

        assertEquals(CheckoutInProgress(checkoutId), checkingOut(checkoutId).expire(at).getError())
    }

    @Test
    fun `an expired cart is removed rather than changed`() {
        val cart = cartWithTwoItems()
        val expired = cart.expire(addedAt + Cart.EXPIRES_AFTER).unwrap()

        assertFailsWith<IllegalStateException> { cart.applyEvent(expired) }
    }

    @Test
    fun `replaying nothing finds no cart`() {
        assertNull(Cart.replay(emptyList()))
    }

    @Test
    fun `replaying a history that does not start with the cart's creation is a bug`() {
        assertFailsWith<IllegalStateException> { Cart.replay(listOf(itemAdded(sequenceNumber = 1))) }
    }

    @Test
    fun `restoring a negative version or a repeated product is a bug`() {
        val item = Cart.StoredItem(productA, productVersion = 0, quantity = 1, updatedAt = addedAt)

        assertFailsWith<IllegalArgumentException> {
            Cart.restore(cartId, owner, version = -1, items = listOf(item), updatedAt = addedAt, checkoutId = null, mergedFrom = emptySet())
        }
        assertFailsWith<IllegalArgumentException> {
            Cart.restore(cartId, owner, version = 2, items = listOf(item, item), updatedAt = addedAt, checkoutId = null, mergedFrom = emptySet())
        }
    }

    // Another cart of the owner's, at version 2, holding 3 of productB and 1 of productC
    private val productC = ProductId.random()
    private val otherCartId = CartId.random()
    private fun otherCart() = Cart.applyCreate(otherCartId, owner, createdAt)
        .change { it.addItem(productB, productVersion = 1, quantity = 3, updatedAt = addedAt) }
        .change { it.addItem(productC, productVersion = 4, quantity = 1, updatedAt = addedAt) }

    @Test
    fun `a cart moves to another shopper, even while a checkout holds it`() {
        val newOwner = ShopperId.random()
        val held = checkingOut(CheckoutId.random())

        val event = held.changeOwner(newOwner, updatedAt).unwrap()
        val moved = held.applyEvent(event)

        assertEquals(CartOwnerChanged(cartId, sequenceNumber = 4, createdAt = updatedAt, newOwner), event)
        assertEquals(newOwner, moved.owner)
        assertEquals(held.checkoutId, moved.checkoutId)
        assertEquals(held.items.map { it.quantity }, moved.items.map { it.quantity })
    }

    @Test
    fun `a cart can't move to the shopper it belongs to`() {
        assertEquals(CartAlreadyOwned(cartId, owner), emptyCart().changeOwner(owner, updatedAt).getError())
    }

    @Test
    fun `merging adds the other cart's quantities, keeping this cart's versions, and adds what only the other has`() {
        val cart = cartWithTwoItems()

        val event = cart.merge(otherCart(), updatedAt).unwrap()
        val merged = cart.applyEvent(event)

        assertEquals(
            CartItemsMerged(
                cartId,
                sequenceNumber = 3,
                createdAt = updatedAt,
                from = otherCartId,
                items = listOf(MergedItem(productB, productVersion = 0, quantity = 5), MergedItem(productC, productVersion = 4, quantity = 1))
            ),
            event
        )
        assertEquals(listOf(productA to 1, productB to 5, productC to 1), merged.items.map { it.productId to it.quantity })
        assertEquals(listOf(0, 0, 4), merged.items.map { it.productVersion })
        assertEquals(setOf(otherCartId), merged.mergedFrom)
        assertEquals(CartAlreadyMerged(otherCartId), merged.merge(otherCart(), updatedAt).getError())
    }

    @Test
    fun `merging caps a quantity at the most a cart can hold`() {
        val full = emptyCart().change { it.addItem(productB, productVersion = 0, quantity = Cart.MAX_QUANTITY, updatedAt = addedAt) }

        val merged = full.applyEvent(full.merge(otherCart(), updatedAt).unwrap())

        assertEquals(Cart.MAX_QUANTITY, merged.findItemByProductId(productB)?.quantity)
    }

    @Test
    fun `merging waits while a checkout holds either cart`() {
        val checkoutId = CheckoutId.random()
        val heldOther = otherCart().change { it.startCheckout(checkoutId, updatedAt) }

        assertEquals(CheckoutInProgress(checkoutId), checkingOut(checkoutId).merge(otherCart(), updatedAt).getError())
        assertEquals(CheckoutInProgress(checkoutId), cartWithTwoItems().merge(heldOther, updatedAt).getError())
        assertEquals(CheckoutInProgress(checkoutId), heldOther.mergeInto(cartId, updatedAt).getError())
    }

    @Test
    fun `merging a cart into itself or another shopper's is a bug`() {
        val _ = assertFailsWith<IllegalArgumentException> { cartWithTwoItems().merge(cartWithTwoItems(), updatedAt) }
        val _ = assertFailsWith<IllegalArgumentException> {
            cartWithTwoItems().merge(Cart.applyCreate(otherCartId, ShopperId.random(), createdAt), updatedAt)
        }
    }

    @Test
    fun `a merged cart is removed, so applying anything to it or merging it twice is a bug`() {
        val merged = otherCart().mergeInto(cartId, updatedAt).unwrap()
        val cart = cartWithTwoItems()
        val twice = cart.applyEvent(cart.merge(otherCart(), updatedAt).unwrap())

        assertEquals(CartMerged(otherCartId, sequenceNumber = 3, createdAt = updatedAt, into = cartId), merged)
        assertNull(Cart.replay(listOf(Cart.create(otherCartId, owner, createdAt), CartMerged(otherCartId, sequenceNumber = 1, createdAt = updatedAt, into = cartId))))
        val _ = assertFailsWith<IllegalStateException> { otherCart().applyEvent(merged) }
        val _ = assertFailsWith<IllegalStateException> {
            twice.applyEvent(CartItemsMerged(cartId, sequenceNumber = 4, createdAt = updatedAt, from = otherCartId, items = emptyList()))
        }
    }
}
