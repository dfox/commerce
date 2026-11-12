package io.dfox.commerce.domain.sales.cart

import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.published.CheckoutId
import com.github.michaelbull.result.Ok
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
    private val productA = ProductId.random()
    private val productB = ProductId.random()
    private val createdAt = Instant.parse("2026-01-01T12:00:00Z")
    private val addedAt = Instant.parse("2026-01-02T12:00:00Z")
    private val updatedAt = Instant.parse("2026-01-03T12:00:00Z")

    private fun emptyCart() = Cart.applyCreate(cartId, createdAt)

    // Version 2, holding 1 of productA and 2 of productB
    private fun cartWithTwoItems() = emptyCart()
        .applyMutation {
            it.addItem(
                productId = productA,
                productVersion = 0,
                quantity = 1,
                updatedAt = addedAt
            )
        }.unwrap().entity
        .applyMutation {
            it.addItem(
                productId = productB,
                productVersion = 0,
                quantity = 2,
                updatedAt = addedAt
            )
        }.unwrap().entity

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
    fun testProductIdsHasEachProductInTheCart() {
        assertEquals(emptySet(), emptyCart().productIds)
        assertEquals(setOf(productA, productB), cartWithTwoItems().productIds)
    }

    @Test
    fun testCartCheckedOutEmptiesCartAndIncrementsVersion() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId).let { it.applyEvent(assertNotNull(it.heldBy(checkoutId)).checkOut(updatedAt)) }

        assertEquals(4, cart.version)
        assertEquals(0, cart.size())
        assertNull(cart.checkoutId)
    }

    private fun checkingOut(checkoutId: CheckoutId) =
        cartWithTwoItems().applyMutation { it.startCheckout(checkoutId, updatedAt) }.unwrap().entity

    @Test
    fun testACheckoutHoldsTheCartSoItsItemsCannotChange() {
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
    fun testEndingTheCheckoutLetsTheCartChangeAgain() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId)
            .let { it.applyEvent(assertNotNull(it.heldBy(checkoutId)).endCheckout(updatedAt)) }

        assertNull(cart.checkoutId)
        assertEquals(2, cart.size())
        assertEquals(5, cart.applyMutation {
            it.addItem(
                productId = productA,
                productVersion = 0,
                quantity = 1,
                updatedAt
            )
        }.unwrap().entity.version)
    }

    @Test
    fun testOnlyTheHoldingCheckoutCanEndOrBuyTheCart() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId)

        assertNull(cart.heldBy(CheckoutId.random()))
        assertNull(cartWithTwoItems().heldBy(checkoutId))
        assertNull(cartWithTwoItems().heldCheckout)
        assertEquals(checkoutId, cart.heldBy(checkoutId)?.checkoutId)
        assertEquals(checkoutId, cart.heldCheckout?.checkoutId)
    }

    @Test
    fun testTheHoldingCheckoutEndsOrBuysTheCartAtItsNextVersion() {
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
    fun testCheckoutEventsThatDoNotMatchTheCartAreRejected() {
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
    fun testCartCheckedOutRejectsUnexpectedSequenceNumber() {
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
    fun testCartCanBeReusedAfterCheckout() {
        val checkoutId = CheckoutId.random()
        val cart = checkingOut(checkoutId)
            .let { it.applyEvent(assertNotNull(it.heldBy(checkoutId)).checkOut(updatedAt)) }
            .applyMutation {
                it.addItem(
                    productId = productA,
                    productVersion = 0,
                    quantity = 4,
                    updatedAt
                )
            }.unwrap().entity

        assertEquals(5, cart.version)
        assertEquals(4, cart.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testCreateReturnsCartCreatedEvent() {
        val event = Cart.create(cartId, createdAt)

        assertEquals(cartId, event.id)
        assertEquals(0, event.sequenceNumber)
        assertEquals(createdAt, event.createdAt)
    }

    @Test
    fun testApplyCreateFromEventReturnsEmptyCart() {
        val cart = Cart.applyCreate(CartCreated(cartId, createdAt))

        assertEquals(cartId, cart.id)
        assertEquals(0, cart.version)
        assertEquals(0, cart.size())
    }

    @Test
    fun testApplyCreateFromIdReturnsEmptyCart() {
        val cart = Cart.applyCreate(cartId, createdAt)

        assertEquals(cartId, cart.id)
        assertEquals(0, cart.version)
        assertEquals(0, cart.size())
    }

    @Test
    fun testChangeCartPassesTheCartAndReturnsTheNewCartWithItsEvent() {
        val cart = emptyCart()
        var received: Cart? = null

        val result = cart.applyMutation { current ->
            received = current
            Ok(itemAdded(1))
        }.unwrap()

        assertSame(cart, received)
        assertEquals(itemAdded(1), result.event)
        assertEquals(1, result.entity.version)
        assertEquals(1, result.entity.findItemByProductId(productA)?.quantity)
    }

    @Test
    fun testChangeCartReturnsTheMutationsErrorWithoutChangingTheCart() {
        val cart = emptyCart()

        val result = cart.applyMutation { it.removeItem(productA, updatedAt) }

        assertEquals(ItemNotInCart(productA), result.getError())
        assertEquals(0, cart.version)
    }

    @Test
    fun testApplyEventRejectsSequenceNumberAheadOfNextVersion() {
        val error = assertFailsWith<IllegalStateException> {
            emptyCart().applyEvent(itemAdded(2))
        }

        assertEquals(
            "Invalid sequence number: Version: 0, SequenceNumber: 2",
            error.message
        )
    }

    @Test
    fun testApplyEventRejectsSequenceNumberEqualToCurrentVersion() {
        val error = assertFailsWith<IllegalStateException> {
            cartWithTwoItems().applyEvent(itemAdded(2))
        }

        assertEquals(
            "Invalid sequence number: Version: 2, SequenceNumber: 2",
            error.message
        )
    }

    @Test
    fun testApplyEventRejectsSequenceNumberBehindCurrentVersion() {
        val error = assertFailsWith<IllegalStateException> {
            cartWithTwoItems().applyEvent(itemAdded(1))
        }

        assertEquals(
            "Invalid sequence number: Version: 2, SequenceNumber: 1",
            error.message
        )
    }

    @Test
    fun testApplyEventRejectsCartCreated() {
        val event: CartEvent = Cart.create(cartId, createdAt)

        val error = assertFailsWith<IllegalStateException> {
            emptyCart().applyEvent(event)
        }

        assertEquals("Cannot apply CartCreated to existing cart", error.message)
    }

    @Test
    fun testApplyEventDoesNotChangeOriginalCart() {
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
    fun testCartItemAddedAppendsItem() {
        val cart = emptyCart()
            .applyMutation {
                it.addItem(
                    productId = productA,
                    productVersion = 0,
                    quantity = 1,
                    updatedAt = addedAt
                )
            }.unwrap().entity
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
    fun testCartItemRemovedRemovesOnlyMatchingItem() {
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
    fun testCartItemRemovedRejectsUnknownProduct() {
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
    fun testCartItemQuantityUpdatedChangesOnlyMatchingItem() {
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
    fun testCartItemQuantityUpdatedRejectsUnknownProduct() {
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
    fun testCartItemQuantityUpdatedKeepsItemPosition() {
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
    fun testFindItemByProductIdReturnsMatchingItem() {
        val item = assertNotNull(cartWithTwoItems().findItemByProductId(productB))

        assertEquals(productB, item.productId)
        assertEquals(2, item.quantity)
        assertEquals(addedAt, item.updatedAt)
    }

    @Test
    fun testFindItemByProductIdReturnsNullWhenMissing() {
        assertNull(cartWithTwoItems().findItemByProductId(ProductId.random()))
    }

    @Test
    fun testSizeCountsDistinctItemsNotQuantities() {
        assertEquals(0, emptyCart().size())
        assertEquals(2, cartWithTwoItems().size())
    }

    @Test
    fun testAddItemForNewProductReturnsCartItemAdded() {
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
    fun testAddItemForDifferentProductKeepsExistingItems() {
        val cart = emptyCart().applyMutation {
            it.addItem(
                productId = productA,
                productVersion = 0,
                quantity = 1,
                updatedAt = addedAt
            )
        }.unwrap().entity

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
    fun testAddItemForExistingProductReturnsSummedQuantity() {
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
    fun testAddItemRejectsZeroAndNegativeQuantities() {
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
    fun testApplyEventRejectsEventForAnotherCart() {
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
    fun testCartItemAddedRejectsProductAlreadyInCart() {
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
    fun testCartItemAddedRejectsZeroAndNegativeQuantities() {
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
    fun testCartItemQuantityUpdatedRejectsZeroAndNegativeQuantities() {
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
    fun testAddItemDoesNotChangeCart() {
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
    fun testAddItemRejectsSumAboveMaxQuantity() {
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
    fun testAddItemAllowsSumUpToMaxQuantity() {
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
    fun testAddItemAfterRemoveReturnsCartItemAddedWithNewQuantity() {
        val cart = cartWithTwoItems()
            .applyMutation { it.removeItem(productA, updatedAt) }.unwrap().entity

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
    fun testUpdateQuantityReturnsCartItemQuantityUpdated() {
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
    fun testUpdateQuantityRejectsZeroAndNegativeQuantities() {
        val cart = cartWithTwoItems()

        listOf(0, -1, Cart.MAX_QUANTITY + 1).forEach { quantity ->
            val result = cart.updateQuantity(productA, quantity, updatedAt)

            assertEquals(InvalidQuantity(quantity), result.getError())
        }
    }

    @Test
    fun testUpdateQuantityRejectsUnknownProduct() {
        val unknownProduct = ProductId.random()

        val result = cartWithTwoItems().updateQuantity(unknownProduct, 1, updatedAt)

        assertEquals(ItemNotInCart(unknownProduct), result.getError())
    }

    @Test
    fun testRemoveItemReturnsCartItemRemoved() {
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
    fun testRemoveItemRejectsUnknownProduct() {
        val unknownProduct = ProductId.random()

        val result = cartWithTwoItems().removeItem(unknownProduct, updatedAt)

        assertEquals(ItemNotInCart(unknownProduct), result.getError())
    }

    @Test
    fun testCartItemRejectsZeroAndNegativeQuantities() {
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
    fun testReplayingEventsRebuildsSameCart() {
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
    fun testAQuantityChangeKeepsTheProductVersionFromWhenItWasAdded() {
        val added = emptyCart().applyMutation {
            it.addItem(
                productId = productA,
                productVersion = 3,
                quantity = 1,
                updatedAt = addedAt
            )
        }.unwrap().entity
        val increased = added.applyMutation {
            it.addItem(
                productId = productA,
                productVersion = 5,
                quantity = 1,
                updatedAt
            )
        }.unwrap().entity
        val updated = increased.applyMutation { it.updateQuantity(productA, 4, updatedAt) }.unwrap().entity

        assertEquals(3, added.findItemByProductId(productA)?.productVersion)
        assertEquals(3, increased.findItemByProductId(productA)?.productVersion)
        assertEquals(3, updated.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun testAddingAnItemAgainAfterRemovingItRecordsTheNewVersion() {
        val cart = emptyCart()
            .applyMutation {
                it.addItem(
                    productId = productA,
                    productVersion = 3,
                    quantity = 1,
                    updatedAt = addedAt
                )
            }.unwrap().entity
            .applyMutation { it.removeItem(productA, updatedAt) }.unwrap().entity
            .applyMutation {
                it.addItem(
                    productId = productA,
                    productVersion = 5,
                    quantity = 1,
                    updatedAt
                )
            }.unwrap().entity

        assertEquals(5, cart.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun testChangingTheProductVersionRecordsItAndKeepsTheQuantity() {
        val (cart, event) = cartWithTwoItems().applyMutation { it.changeProductVersion(productB, 4, updatedAt) }.unwrap()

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
    fun testChangingTheProductVersionRejectsAProductNotInTheCart() {
        val unknown = ProductId.random()

        assertEquals(ItemNotInCart(unknown), cartWithTwoItems().changeProductVersion(unknown, 1, updatedAt).getError())
    }

    @Test
    fun testChangingTheProductVersionRejectsAVersionThatIsNotNewer() {
        val cart = cartWithTwoItems().applyMutation { it.changeProductVersion(productA, 2, updatedAt) }.unwrap().entity

        assertEquals(ProductVersionNotNewer(productA, 2, 2), cart.changeProductVersion(productA, 2, updatedAt).getError())
        assertEquals(ProductVersionNotNewer(productA, 2, 1), cart.changeProductVersion(productA, 1, updatedAt).getError())
    }

    @Test
    fun testCartItemProductVersionChangedRejectsAVersionThatIsNotNewer() {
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
    fun testCartItemProductVersionChangedRejectsUnknownProduct() {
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
    fun testAQuantityChangeKeepsTheChangedProductVersion() {
        val cart = cartWithTwoItems()
            .applyMutation { it.changeProductVersion(productA, 2, updatedAt) }.unwrap().entity
            .applyMutation { it.updateQuantity(productA, 3, updatedAt) }.unwrap().entity

        assertEquals(2, cart.findItemByProductId(productA)?.productVersion)
    }

    @Test
    fun testEachEventMovesWhenTheCartWasLastChanged() {
        assertEquals(createdAt, emptyCart().updatedAt)
        assertEquals(addedAt, cartWithTwoItems().updatedAt)
    }

    @Test
    fun testACartExpiresOnceItHasGoneUnchangedForLongEnough() {
        val cart = cartWithTwoItems()
        val at = addedAt + Cart.EXPIRES_AFTER

        assertEquals(Ok(CartExpired(cartId, sequenceNumber = 3, createdAt = at)), cart.expire(at))
    }

    @Test
    fun testACartChangedRecentlyCannotExpire() {
        val cart = cartWithTwoItems()
        val at = addedAt + Cart.EXPIRES_AFTER - 1.seconds

        assertEquals(CartNotExpired(cartId, expiresAt = addedAt + Cart.EXPIRES_AFTER), cart.expire(at).getError())
    }

    @Test
    fun testACartHeldByACheckoutCannotExpire() {
        val checkoutId = CheckoutId.random()
        val at = updatedAt + Cart.EXPIRES_AFTER

        assertEquals(CheckoutInProgress(checkoutId), checkingOut(checkoutId).expire(at).getError())
    }

    @Test
    fun testAnExpiredCartIsRemovedRatherThanChanged() {
        val cart = cartWithTwoItems()
        val expired = cart.expire(addedAt + Cart.EXPIRES_AFTER).unwrap()

        assertFailsWith<IllegalStateException> { cart.applyEvent(expired) }
    }
}
