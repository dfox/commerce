package io.dfox.commerce.domain.catalog.showcase

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class ShowcaseTest {

    private val id = ShowcaseId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun created() = Showcase.create(id, ShowcaseName.HOME, emptyList(), at).unwrap()

    // Version 0, showing nothing
    private fun showcase() = Showcase.applyCreate(created())

    /** The showcase at version [products]'s size, showing them in order */
    private fun showing(products: List<ProductId>): Showcase =
        products.fold(showcase()) { showcase, productId -> showcase.applyEvent(showcase.addProduct(productId, at).unwrap()) }

    @Test
    fun `create starts empty at version zero`() {
        val showcase = showcase()

        assertEquals(id, showcase.id)
        assertEquals(0, showcase.version)
        assertEquals(at, showcase.createdAt)
        assertEquals(ShowcaseName.HOME, showcase.name)
        assertEquals(emptyList(), showcase.products)
    }

    @Test
    fun `create can start with products in order`() {
        val first = ProductId.random()
        val second = ProductId.random()

        val created = Showcase.create(id, ShowcaseName.HOME, listOf(first, second), at).unwrap()

        assertEquals(listOf(first, second), Showcase.applyCreate(created).products)
    }

    @Test
    fun `create refuses a product twice or more than the limit`() {
        val repeated = ProductId.random()
        val tooMany = List(Showcase.MAX_PRODUCTS + 1) { ProductId.random() }

        assertEquals(ProductAlreadyShown(id, repeated), Showcase.create(id, ShowcaseName.HOME, listOf(repeated, ProductId.random(), repeated), at).getError())
        assertEquals(ShowcaseFull(id, Showcase.MAX_PRODUCTS), Showcase.create(id, ShowcaseName.HOME, tooMany, at).getError())
    }

    @Test
    fun `a product is added after the others so the first stays first`() {
        val first = ProductId.random()
        val second = ProductId.random()

        val added = showing(listOf(first)).addProduct(second, at).unwrap()

        assertEquals(ShowcaseProductAdded(id, sequenceNumber = 2, createdAt = at, second), added)
        assertEquals(listOf(first, second), showing(listOf(first)).applyEvent(added).products)
    }

    @Test
    fun `a product cannot be shown twice`() {
        val productId = ProductId.random()

        assertEquals(ProductAlreadyShown(id, productId), showing(listOf(productId)).addProduct(productId, at).getError())
    }

    @Test
    fun `a showcase holds at most its limit of products`() {
        val full = showing(List(Showcase.MAX_PRODUCTS) { ProductId.random() })

        assertEquals(ShowcaseFull(id, Showcase.MAX_PRODUCTS), full.addProduct(ProductId.random(), at).getError())
    }

    @Test
    fun `removing a product keeps the others in order`() {
        val first = ProductId.random()
        val second = ProductId.random()
        val third = ProductId.random()
        val showcase = showing(listOf(first, second, third))

        val removed = showcase.removeProduct(second, at).unwrap()

        assertEquals(ShowcaseProductRemoved(id, sequenceNumber = 4, createdAt = at, second), removed)
        assertEquals(listOf(first, third), showcase.applyEvent(removed).products)
    }

    @Test
    fun `only a product the showcase shows can be removed`() {
        val productId = ProductId.random()

        assertEquals(ProductNotShown(id, productId), showcase().removeProduct(productId, at).getError())
    }

    @Test
    fun `reordering shows the products in the new order`() {
        val first = ProductId.random()
        val second = ProductId.random()
        val showcase = showing(listOf(first, second))

        val reordered = assertNotNull(showcase.reorder(listOf(second, first), at).unwrap())

        assertEquals(ShowcaseProductsReordered(id, sequenceNumber = 3, createdAt = at, listOf(second, first)), reordered)
        assertEquals(listOf(second, first), showcase.applyEvent(reordered).products)
    }

    @Test
    fun `reordering into the same order decides nothing`() {
        val first = ProductId.random()
        val second = ProductId.random()

        assertNull(showing(listOf(first, second)).reorder(listOf(first, second), at).unwrap())
    }

    @Test
    fun `a new order must hold each product once and nothing else`() {
        val first = ProductId.random()
        val second = ProductId.random()
        val other = ProductId.random()
        val showcase = showing(listOf(first, second))

        listOf(listOf(first), listOf(first, first), listOf(first, other), listOf(first, second, other)).forEach { order ->
            assertEquals(ShowcaseOrderMismatch(id, listOf(first, second), order), showcase.reorder(order, at).getError())
        }
    }

    @Test
    fun `replay leaves the showcase as its events do`() {
        val productId = ProductId.random()
        val added = showcase().addProduct(productId, at).unwrap()

        assertEquals(showcase(), Showcase.replay(listOf(created())))
        assertEquals(showcase().applyEvent(added), Showcase.replay(listOf(created(), added)))
        assertNull(Showcase.replay(emptyList()))
    }

    @Test
    fun `replay rejects a history that does not start with its creation`() {
        val added = showcase().addProduct(ProductId.random(), at).unwrap()

        assertFailsWith<IllegalStateException> { Showcase.replay(listOf(added)) }
    }

    @Test
    fun `restore keeps what a store saved`() {
        val products = listOf(ProductId.random(), ProductId.random())

        assertEquals(showing(products), Showcase.restore(id, version = 2, createdAt = at, ShowcaseName.HOME, products))
    }

    @Test
    fun `restore rejects a negative version`() {
        assertFailsWith<IllegalArgumentException> { Showcase.restore(id, version = -1, createdAt = at, ShowcaseName.HOME, emptyList()) }
    }

    @Test
    fun `a showcase cannot hold a product twice or more than its limit`() {
        val productId = ProductId.random()
        val tooMany = List(Showcase.MAX_PRODUCTS + 1) { ProductId.random() }

        listOf(listOf(productId, productId), tooMany).forEach { products ->
            assertFailsWith<IllegalArgumentException> { Showcase.restore(id, version = 1, createdAt = at, ShowcaseName.HOME, products) }
        }
    }

    @Test
    fun `apply event rejects an event out of sequence`() {
        val event = ShowcaseProductAdded(id, sequenceNumber = 2, createdAt = at, ProductId.random())

        assertFailsWith<IllegalStateException> { showcase().applyEvent(event) }
    }

    @Test
    fun `apply event rejects another showcase's event`() {
        val event = ShowcaseProductAdded(ShowcaseId.random(), sequenceNumber = 1, createdAt = at, ProductId.random())

        assertFailsWith<IllegalStateException> { showcase().applyEvent(event) }
    }

    @Test
    fun `apply event rejects a second creation`() {
        val event = created()

        assertFailsWith<IllegalStateException> { showcase().applyEvent(event) }
    }
}
