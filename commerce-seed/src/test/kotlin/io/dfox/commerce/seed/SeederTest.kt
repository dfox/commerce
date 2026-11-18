package io.dfox.commerce.seed

import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeEvent
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.Inventory
import io.mockk.MockKMatcherScope
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

/** What the seeder saves, and what it passes over because an earlier seed saved it */
class SeederTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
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
    ) { at }

    // The events that seeding the lamp saves: creating it, then adding its photo
    private val lampCreated = Product.create(
        lampId,
        sku = lamp.sku,
        texts = lamp.texts,
        attributes = lamp.attributeValues,
        price = cents(lamp.priceMinorUnits),
        createdAt = at
    ).unwrap()
    private val photoAdded = Product.applyCreate(lampCreated).addPhoto(lamp.photo.id, at).unwrap()

    // The events that seeding every attribute saves
    private val attributesCreated = Fixtures.attributes.map { attribute -> Attribute.create(attribute.id, attribute.names, at).unwrap() }

    // Every event each repository saved, in order
    private val attributeSaves = mutableListOf<AttributeEvent>()
    private val productSaves = mutableListOf<ProductEvent>()

    /** The lamp as it's saved, with its photo if [withPhoto] */
    private fun savedLamp(withPhoto: Boolean): Product {
        val created = Product.applyCreate(lampCreated)
        return if (withPhoto) created.applyEvent(photoAdded) else created
    }

    /** Storing the lamp's photo, which is checked by its bytes, since a photo has no equality of its own */
    private suspend fun MockKMatcherScope.storingTheLampsPhoto() =
        photoStore.save(lamp.photo.id, match { photo -> photo.bytes().contentEquals(lamp.photo.bytes()) })

    init {
        every { sweeper.sweepsHere() } returns true
        coEvery { attributeRepository.save(capture(attributeSaves)) } returns Ok(Unit)
        every { productRepository.newId(sku("LAMP-1")) } returns lampId
        coEvery { productRepository.save(capture(productSaves)) } returns Ok(Unit)
        coEvery { productRepository.findById(lampId) } returns savedLamp(withPhoto = false)
        coEvery { photoStore.contains(lamp.photo.id) } returns false
        coEvery { storingTheLampsPhoto() } returns Unit
        coEvery { inventory.receiveFirst(lampId, 5, at) } returns Ok(Unit)
    }

    @Test
    fun testSeedsEveryAttributeThenEachProductWithItsPhotoAndFirstStockThenBuildsTheSearch() = runBlocking {
        seeder.seedShop()

        assertEquals<List<AttributeEvent>>(attributesCreated, attributeSaves)
        assertEquals(listOf<ProductEvent>(lampCreated, photoAdded), productSaves)
        coVerifyCalled { storingTheLampsPhoto() }
        coVerifyCalled { inventory.receiveFirst(lampId, 5, at) }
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
        attributesCreated.forEach { created ->
            coEvery { attributeRepository.save(created) } returns Err(AttributeAlreadyExists(created.attributeId))
        }
        coEvery { productRepository.save(lampCreated) } returns Err(DuplicateSku(sku("LAMP-1")))
        coEvery { productRepository.findBySku(sku("LAMP-1")) } returns savedLamp(withPhoto = false)

        seeder.seedShop()

        coVerifyCalled { storingTheLampsPhoto() }
        assertEquals(listOf<ProductEvent>(photoAdded), productSaves)
        // Receiving a first stock does nothing for a product that has had some, so it's safe to ask again
        coVerifyCalled { inventory.receiveFirst(lampId, 5, at) }
        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun testAPhotoThatsStoredAndOnTheProductAlreadyIsLeftAlone() = runBlocking {
        coEvery { photoStore.contains(lamp.photo.id) } returns true
        coEvery { productRepository.findById(lampId) } returns savedLamp(withPhoto = true)

        seeder.seedShop()

        coVerifyCalled(times = 0) { photoStore.save(any(), any()) }
        assertEquals(listOf<ProductEvent>(lampCreated), productSaves)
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

        coVerifyCalled { inventory.receiveFirst(lampId, 5, at) }
        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun testANodeThatHasSeededSinceItBecameTheSweeperDoesNotSeedAgain() = runBlocking {
        seeder.seedShop()
        seeder.seedShop()

        coVerifyCalled(times = 1) { productSearch.buildIfNew() }
    }
}
