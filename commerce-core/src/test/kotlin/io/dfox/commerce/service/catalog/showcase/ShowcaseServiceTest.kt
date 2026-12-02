package io.dfox.commerce.service.catalog.showcase

import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.showcase.ProductAlreadyShown
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseRepository
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError.ProductNotFound
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError.ShowcaseNotFound
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError.ShowcaseRefused
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.service.sales.cart.ProductView
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import com.github.michaelbull.result.Err
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant

class ShowcaseServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val showcaseRepository = mockk<ShowcaseRepository>()
    private val productRepository = mockk<ProductRepository>()
    private val inventory = mockk<Inventory>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = ShowcaseService(showcaseRepository, productRepository, inventory, serviceLog) { at }

    private val home = ShowcaseName.HOME
    private val lamp = newProduct(ProductId.random(), "Lamp")
    private val vase = newProduct(ProductId.random(), "Vase")

    // Version 1, showing the lamp
    private val showcase = Showcase.applyCreate(Showcase.create(ShowcaseId.random(), home, emptyList(), at).unwrap()).let { created ->
        created.applyEvent(created.addProduct(lamp.id, at).unwrap())
    }

    // Every event the repository saved, in order
    private val saves = mutableListOf<ShowcaseEvent>()

    init {
        coEvery { showcaseRepository.findByName(home) } returns showcase
        coEvery { showcaseRepository.save(capture(saves)) } returns Ok(Unit)
        coEvery { productRepository.findById(any()) } returns null
        coEvery { productRepository.findById(lamp.id) } returns lamp
        coEvery { productRepository.findById(vase.id) } returns vase
        // Stubbed set by set, since MockK hands an answer the IDs' UUIDs
        coEvery { productRepository.findByIds(setOf(lamp.id)) } returns mapOf(lamp.id to lamp)
        coEvery { productRepository.findByIds(setOf(lamp.id, vase.id)) } returns mapOf(lamp.id to lamp, vase.id to vase)
        coEvery { productRepository.findByIds(setOf(vase.id)) } returns mapOf(vase.id to vase)
        coEvery { inventory.findAvailability(setOf(lamp.id), at) } returns mapOf(lamp.id to 7)
        coEvery { inventory.findAvailability(setOf(lamp.id, vase.id), at) } returns mapOf(lamp.id to 7, vase.id to 0)
        coEvery { inventory.findAvailability(setOf(vase.id), at) } returns mapOf(vase.id to 0)
    }

    /** The showcase at the next version, as the repository then has it */
    private fun stored(event: ShowcaseEvent): Showcase =
        showcase.applyEvent(event).also { next -> coEvery { showcaseRepository.findByName(home) } returns next }

    @Test
    fun `finds the showcase with each product and how many are available`() = runBlocking {
        assertEquals(ShowcaseView(showcase, listOf(ProductView(lamp, available = 7))), service.findShowcase(home).unwrap())
    }

    @Test
    fun `a showcase that does not exist is not found`() = runBlocking {
        val summer = ShowcaseName.of("summer").unwrap()
        coEvery { showcaseRepository.findByName(summer) } returns null

        assertEquals(ShowcaseNotFound(summer), service.findShowcase(summer).getError())
        coVerifyCalled { serviceLog.recordError(ShowcaseNotFound(summer)) }
    }

    @Test
    fun `adding a product shows it after the others`() = runBlocking {
        val added = service.addProduct(home, version = 1, vase.id).unwrap()

        assertEquals(listOf(ProductView(lamp, available = 7), ProductView(vase, available = 0)), added.products)
        assertEquals(listOf<ShowcaseEvent>(showcase.addProduct(vase.id, at).unwrap()), saves)
    }

    @Test
    fun `a product that does not exist cannot be added`() = runBlocking {
        val missing = ProductId.random()

        assertEquals(ProductNotFound(missing), service.addProduct(home, version = 1, missing).getError())
        coVerifyCalled { serviceLog.recordError(ProductNotFound(missing)) }
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `what the showcase refuses is passed on`() = runBlocking {
        val refused = ShowcaseRefused(ProductAlreadyShown(showcase.id, lamp.id))

        assertEquals(refused, service.addProduct(home, version = 1, lamp.id).getError())
        coVerifyCalled { serviceLog.recordError(refused) }
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `a change from a stale version is refused`() = runBlocking {
        val refused = ShowcaseRefused(ShowcaseVersionConflict(showcase.id, currentVersion = 1, sequenceNumber = 1))

        assertEquals(refused, service.removeProduct(home, version = 0, lamp.id).getError())
        coVerifyCalled { serviceLog.recordError(refused) }
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `a change to a showcase that does not exist is not found`() = runBlocking {
        val summer = ShowcaseName.of("summer").unwrap()
        coEvery { showcaseRepository.findByName(summer) } returns null

        assertEquals(ShowcaseNotFound(summer), service.addProduct(summer, version = 0, lamp.id).getError())
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `removing and reordering saves the change`() = runBlocking {
        val withBoth = stored(showcase.addProduct(vase.id, at).unwrap())
        saves.clear()

        val removed = service.removeProduct(home, version = 2, lamp.id).unwrap()
        assertEquals(listOf(ProductView(vase, available = 0)), removed.products)

        val reordered = service.reorder(home, version = 2, listOf(vase.id, lamp.id)).unwrap()
        assertEquals(listOf(vase.id, lamp.id), reordered.showcase.products)

        assertEquals(
            listOf<ShowcaseEvent>(withBoth.removeProduct(lamp.id, at).unwrap(), checkNotNull(withBoth.reorder(listOf(vase.id, lamp.id), at).unwrap())),
            saves
        )
    }

    @Test
    fun `reordering into the same order saves nothing`() = runBlocking {
        assertEquals(showcase, service.reorder(home, version = 1, listOf(lamp.id)).unwrap().showcase)
        assertEquals(emptyList(), saves)
    }

    @Test
    fun `a showcase naming a product that is missing is a bug`() {
        coEvery { productRepository.findByIds(setOf(lamp.id)) } returns emptyMap()

        val _ = assertFailsWith<IllegalStateException> { runBlocking { service.findShowcase(home) } }
    }

    @Test
    fun `a change saved first by another request is refused`() = runBlocking {
        val conflict = ShowcaseVersionConflict(showcase.id, currentVersion = 2, sequenceNumber = 2)
        coEvery { showcaseRepository.save(showcase.addProduct(vase.id, at).unwrap()) } returns Err(conflict)

        assertEquals(ShowcaseRefused(conflict), service.addProduct(home, version = 1, vase.id).getError())
        coVerifyCalled { serviceLog.recordError(ShowcaseRefused(conflict)) }
    }
}
