package io.dfox.commerce.seed

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.Inventory
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.time.Instant

/** What the seeder saves, and what it passes over because an earlier seed saved it */
class SeederTest {

    private val attributeRepository = mockk<AttributeRepository>()
    private val productRepository = mockk<ProductRepository>()
    private val inventory = mockk<Inventory>()
    private val photoStore = mockk<PhotoStore>()
    private val productSearch = mockk<IndexedProductSearch>(relaxed = true)
    private val sweeper = mockk<Sweeper>()

    // A lamp with 5 in stock, which no earlier seed has saved
    private val lamp = FixtureProduct(
        sku = "LAMP-1",
        name = "Lamp",
        description = "A lamp",
        spanishName = "Lámpara",
        spanishDescription = "Una lámpara",
        priceMinorUnits = 1000
    )
    private val lampId = ProductId.random()
    private val seeder = Seeder(
        attributeRepository,
        productRepository,
        inventory,
        photoStore,
        productSearch,
        sweeper,
        seed = Seed(listOf(lamp), stockBySku = mapOf("LAMP-1" to 5))
    )

    /** The lamp as it's saved, with its photo if [withPhoto] */
    private fun savedLamp(withPhoto: Boolean): Product {
        val created = Product.applyCreate(
            Product.create(lampId, lamp.sku, lamp.texts, lamp.attributeValues, cents(lamp.priceMinorUnits), Instant.parse("2026-01-01T12:00:00Z")).unwrap()
        )
        return if (withPhoto) created.applyEvent(created.addPhoto(lamp.photo.id, Instant.parse("2026-01-01T12:00:00Z")).unwrap()) else created
    }

    init {
        every { sweeper.sweepsHere() } returns true
        coEvery { attributeRepository.save(any()) } returns Ok(Unit)
        every { productRepository.newId(any()) } returns lampId
        coEvery { productRepository.save(any()) } returns Ok(Unit)
        coEvery { productRepository.findById(lampId) } returns savedLamp(withPhoto = false)
        coEvery { photoStore.contains(any()) } returns false
        coEvery { photoStore.save(any(), any()) } returns Unit
        coEvery { inventory.receiveFirst(any(), any(), any()) } returns Ok(Unit)
    }

    @Test
    fun testSeedsEveryAttributeThenEachProductWithItsPhotoAndFirstStockThenBuildsTheSearch() = runBlocking {
        seeder.seedShop()

        coVerifyCalled(times = Fixtures.attributes.size) { attributeRepository.save(any()) }
        coVerifyCalled { productRepository.save(match { it.productId == lampId && it.sequenceNumber == 0 }) }
        coVerifyCalled { photoStore.save(lamp.photo.id, any()) }
        coVerifyCalled { productRepository.save(match { it.productId == lampId && it.sequenceNumber == 1 }) }
        coVerifyCalled { inventory.receiveFirst(lampId, 5, any()) }
        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun testOnlyTheNodeThatSweepsSeeds() = runBlocking {
        every { sweeper.sweepsHere() } returns false

        seeder.seedShop()

        coVerifyCalled(times = 0) { attributeRepository.save(any()) }
        coVerifyCalled(times = 0) { productSearch.buildIfNew() }
    }

    @Test
    fun testWhatAnEarlierSeedSavedIsPassedOverButAProductStillGetsItsPhotoAndFirstStock() = runBlocking {
        // An earlier seed saved the attributes and the lamp, and then stopped
        coEvery { attributeRepository.save(any()) } returns Err(AttributeAlreadyExists(Fixtures.attribute(Fixtures.DEPARTMENT).id))
        coEvery { productRepository.save(match { it.sequenceNumber == 0 }) } returns Err(DuplicateSku(sku("LAMP-1")))
        coEvery { productRepository.findBySku(sku("LAMP-1")) } returns savedLamp(withPhoto = false)

        seeder.seedShop()

        coVerifyCalled { photoStore.save(lamp.photo.id, any()) }
        // Receiving a first stock does nothing for a product that has had some, so it's safe to ask again
        coVerifyCalled { inventory.receiveFirst(lampId, 5, any()) }
        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun testAPhotoThatsStoredAndOnTheProductAlreadyIsLeftAlone() = runBlocking {
        coEvery { photoStore.contains(lamp.photo.id) } returns true
        coEvery { productRepository.findById(lampId) } returns savedLamp(withPhoto = true)

        seeder.seedShop()

        coVerifyCalled(times = 0) { photoStore.save(any(), any()) }
        coVerifyCalled(times = 0) { productRepository.save(match { it.sequenceNumber == 1 }) }
    }

    @Test
    fun testANodeThatStopsSweepingPartWayStopsSeedingAndFinishesOnceItSweepsAgain() = runBlocking {
        // It sweeps as it starts, and stops before the lamp
        every { sweeper.sweepsHere() } returnsMany listOf(true, false, false)

        seeder.seedShop()
        seeder.seedShop()

        coVerifyCalled(times = 0) { inventory.receiveFirst(any(), any(), any()) }
        coVerifyCalled(times = 0) { productSearch.buildIfNew() }

        every { sweeper.sweepsHere() } returns true
        seeder.seedShop()

        coVerifyCalled { inventory.receiveFirst(lampId, 5, any()) }
        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun testANodeThatHasSeededSinceItBecameTheSweeperDoesNotSeedAgain() = runBlocking {
        seeder.seedShop()
        seeder.seedShop()

        coVerifyCalled(times = 1) { productSearch.buildIfNew() }
    }
}
