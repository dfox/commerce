package io.dfox.commerce.seed

import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyAlreadyExists
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.showcase.DuplicateShowcaseName
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseEvent
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseRepository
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
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.messaging.Sweeper
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.LogRecord
import io.dfox.commerce.infrastructure.messaging.PartitionOffset
import io.dfox.commerce.service.Actor
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.withContext
import io.mockk.MockKMatcherScope
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import java.nio.file.Path
import java.util.UUID
import kotlin.io.path.createDirectories
import kotlin.io.path.createTempDirectory
import kotlin.io.path.readText
import kotlin.io.path.writeBytes
import io.dfox.commerce.domain.catalog.attribute.AttributeNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.showcase.ShowcaseVersionConflict
import io.dfox.commerce.domain.inventory.InvalidStockQuantity
import kotlin.test.assertFailsWith
import kotlin.test.Test
import kotlin.test.assertTrue
import kotlin.test.assertEquals
import kotlin.time.Instant
import kotlin.uuid.toKotlinUuid

/** What the seeder saves, and what it passes over because an earlier seed saved it */
class SeederTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val attributeRepository = mockk<AttributeRepository>()
    private val productRepository = mockk<ProductRepository>()
    private val productFamilyRepository = mockk<ProductFamilyRepository>()
    private val showcaseRepository = mockk<ShowcaseRepository>()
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
    private val showcaseId = ShowcaseId.random()
    private val seeder = Seeder(
        attributeRepository,
        productRepository,
        productFamilyRepository,
        showcaseRepository,
        inventory,
        photoStore,
        productSearch,
        sweeper,
        seed = Seed(listOf(lamp), stockBySku = mapOf("LAMP-1" to 5), featuredSkus = listOf("LAMP-1"))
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

    // The lamp's placeholder photo, which is what it gets with no generated image
    private val placeholderId = PhotoId(UUID.nameUUIDFromBytes("photo:LAMP-1".toByteArray()).toKotlinUuid())
    private val placeholderBytes = PlaceholderPhotos.of("LAMP-1", "Lamp")
    private val photoAdded = Product.applyCreate(lampCreated).addPhoto(placeholderId, at).unwrap()

    // The events that seeding every attribute saves
    private val attributesCreated = Fixtures.attributes.map { attribute -> Attribute.create(attribute.id, attribute.names, at).unwrap() }

    // Every event each repository saved, in order
    private val attributeSaves = mutableListOf<AttributeEvent>()
    private val productSaves = mutableListOf<ProductEvent>()
    private val showcaseSaves = mutableListOf<ShowcaseEvent>()

    // The home showcase, featuring the lamp
    private val showcaseCreated = Showcase.create(showcaseId, ShowcaseName.HOME, listOf(lampId), at).unwrap()

    /** The lamp as it's saved, with its photo if [withPhoto] */
    private fun savedLamp(withPhoto: Boolean): Product {
        val created = Product.applyCreate(lampCreated)
        return if (withPhoto) created.applyEvent(photoAdded) else created
    }

    /** Storing the lamp's photo, which is checked by its bytes, since a photo has no equality of its own */
    private suspend fun MockKMatcherScope.storingTheLampsPhoto() =
        photoStore.save(placeholderId, match { photo -> photo.bytes().contentEquals(placeholderBytes) })

    init {
        every { sweeper.sweepsHere() } returns true
        coEvery { attributeRepository.save(capture(attributeSaves)) } returns Ok(Unit)
        every { productRepository.newId(sku("LAMP-1")) } returns lampId
        coEvery { productRepository.save(capture(productSaves)) } returns Ok(Unit)
        coEvery { productRepository.findById(lampId) } returns savedLamp(withPhoto = false)
        coEvery { photoStore.contains(placeholderId) } returns false
        coEvery { storingTheLampsPhoto() } returns Unit
        coEvery { inventory.receiveFirst(lampId, 5, at) } returns Ok(Unit)
        coEvery { productRepository.findBySku(sku("LAMP-1")) } returns savedLamp(withPhoto = true)
        coEvery { showcaseRepository.findByName(ShowcaseName.HOME) } returns null
        every { showcaseRepository.newId(ShowcaseName.HOME) } returns showcaseId
        coEvery { showcaseRepository.save(capture(showcaseSaves)) } returns Ok(Unit)
    }

    @Test
    fun `seeds every attribute then each product with its photo and first stock then builds the search`() = runBlocking {
        seeder.seedShop()

        assertEquals<List<AttributeEvent>>(attributesCreated, attributeSaves)
        assertEquals(listOf<ProductEvent>(lampCreated, photoAdded), productSaves)
        coVerifyCalled { storingTheLampsPhoto() }
        coVerifyCalled { inventory.receiveFirst(lampId, 5, at) }
        assertEquals(listOf<ShowcaseEvent>(showcaseCreated), showcaseSaves)
        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun `a showcase an earlier seed created is left as it is since an admin may have changed it`() = runBlocking {
        coEvery { showcaseRepository.findByName(ShowcaseName.HOME) } returns Showcase.applyCreate(showcaseCreated)

        seeder.seedShop()

        assertEquals(emptyList(), showcaseSaves)
    }

    @Test
    fun `a showcase another node created first is passed over`() = runBlocking {
        coEvery { showcaseRepository.save(showcaseCreated) } returns Err(DuplicateShowcaseName(ShowcaseName.HOME))

        seeder.seedShop()

        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun `only the node that sweeps seeds`() = runBlocking {
        every { sweeper.sweepsHere() } returns false

        seeder.seedShop()

        coVerifyCalled(times = 0) { attributeRepository.save(any()) }
        coVerifyCalled(times = 0) { showcaseRepository.save(any()) }
        coVerifyCalled(times = 0) { productSearch.buildIfNew() }
    }

    @Test
    fun `what an earlier seed saved is passed over but a product still gets its photo and first stock`() = runBlocking {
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
    fun `a photo that's stored and on the product already is left alone`() = runBlocking {
        coEvery { photoStore.contains(placeholderId) } returns true
        coEvery { productRepository.findById(lampId) } returns savedLamp(withPhoto = true)

        seeder.seedShop()

        coVerifyCalled(times = 0) { photoStore.save(any(), any()) }
        assertEquals(listOf<ProductEvent>(lampCreated), productSaves)
    }

    @Test
    fun `a node that stops sweeping part way stops seeding and finishes once it sweeps again`() = runBlocking {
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
    fun `a node that has seeded since it became the sweeper does not seed again`() = runBlocking {
        seeder.seedShop()
        seeder.seedShop()

        coVerifyCalled(times = 1) { productSearch.buildIfNew() }
    }

    @Test
    fun `a generated image takes the placeholder's place and each product's prompt is written`() = runBlocking {
        val generated = generatedImagesWithTheLamps()
        val (imageId, imageAdded) = theLampsImage()
        // An earlier seed, before the image was drawn, gave the lamp its placeholder
        coEvery { productRepository.findById(lampId) } returns savedLamp(withPhoto = true)
        coEvery { photoStore.contains(imageId) } returns false
        coEvery { photoStore.save(imageId, match { photo -> photo.bytes().contentEquals(imageBytes) }) } returns Unit
        val withImage = savedLamp(withPhoto = true).applyEvent(imageAdded)

        seederWith(generated).seedShop()

        val placeholderRemoved = withImage.removePhoto(placeholderId, at).unwrap()
        assertEquals(listOf(lampCreated, imageAdded, placeholderRemoved), productSaves)
        assertEquals("Studio product photograph of Lamp. A lamp ${GeneratedImages.STYLE}", generated.resolve("prompts/LAMP-1").readText())
    }

    @Test
    fun `a placeholder that an earlier seed left beside the generated image is removed`() = runBlocking {
        val generated = generatedImagesWithTheLamps()
        val (imageId, imageAdded) = theLampsImage()
        // An earlier seed added the image, and stopped before removing the placeholder
        val withImage = savedLamp(withPhoto = true).applyEvent(imageAdded)
        coEvery { productRepository.findById(lampId) } returns withImage
        coEvery { photoStore.contains(imageId) } returns true

        seederWith(generated).seedShop()

        val placeholderRemoved = withImage.removePhoto(placeholderId, at).unwrap()
        assertEquals(listOf(lampCreated, placeholderRemoved), productSaves)
    }

    @Test
    fun `an image drawn again takes the place of the one an earlier seed added, and leaves an admin's photo`() = runBlocking {
        val generated = generatedImagesWithTheLamps()
        val seeding = Actor.Process("seeding")
        // An earlier seed added the image as it was first drawn, and then an admin added a photo of their own
        val firstImageId = PhotoId.random()
        val adminPhotoId = PhotoId.random()
        val firstImageAdded = savedLamp(withPhoto = false).addPhoto(firstImageId, at).unwrap()
        val withFirstImage = savedLamp(withPhoto = false).applyEvent(firstImageAdded)
        val adminPhotoAdded = withFirstImage.addPhoto(adminPhotoId, at).unwrap()
        val lamp = withFirstImage.applyEvent(adminPhotoAdded)
        val products = mockk<EventLog<ProductEvent>>()
        every { products.readAll(any(), any()) } returns flowOf(
            productRecord(1, firstImageAdded, seeding),
            productRecord(2, adminPhotoAdded, Actor.Admin("admin"))
        )
        coEvery { productRepository.findById(lampId) } returns lamp
        val imageId = PhotoId(UUID.nameUUIDFromBytes("photo:LAMP-1:".toByteArray() + imageBytes).toKotlinUuid())
        coEvery { photoStore.contains(imageId) } returns false
        coEvery { photoStore.save(imageId, match { photo -> photo.bytes().contentEquals(imageBytes) }) } returns Unit

        withContext(seeding) { seederWith(generated, products).seedShop() }

        val imageAdded = lamp.addPhoto(imageId, at).unwrap()
        val firstImageRemoved = lamp.applyEvent(imageAdded).removePhoto(firstImageId, at).unwrap()
        assertEquals(listOf(lampCreated, imageAdded, firstImageRemoved), productSaves)
    }

    /** [event] as the products topic holds it at [offset], written for [actor] */
    private fun productRecord(offset: Long, event: ProductEvent, actor: Actor): LogRecord<ProductEvent> =
        LogRecord(
            log = "products",
            position = PartitionOffset(0, offset),
            key = lampId.toString(),
            event = Ok(event),
            correlationId = null,
            actor = actor,
            writtenAt = at
        )

    // A generated image for the lamp, which is any PNG that isn't its placeholder
    private val imageBytes = PlaceholderPhotos.of("LAMP-1-GENERATED", "Generated Lamp")

    /** A directory holding the lamp's generated image, and no prompts yet */
    private fun generatedImagesWithTheLamps(): Path {
        val directory = createTempDirectory("generated-images")
        directory.resolve("images").createDirectories().resolve("LAMP-1.png").writeBytes(imageBytes)
        return directory
    }

    /** The generated image's ID, which comes from the SKU and its bytes, and the event adding it to the lamp with its placeholder */
    private fun theLampsImage(): Pair<PhotoId, ProductEvent> {
        val imageId = PhotoId(UUID.nameUUIDFromBytes("photo:LAMP-1:".toByteArray() + imageBytes).toKotlinUuid())
        return imageId to savedLamp(withPhoto = true).addPhoto(imageId, at).unwrap()
    }

    private fun seederWith(generated: Path, products: EventLog<ProductEvent>? = null) = Seeder(
        attributeRepository,
        productRepository,
        productFamilyRepository,
        showcaseRepository,
        inventory,
        photoStore,
        productSearch,
        sweeper,
        seed = Seed(listOf(lamp), stockBySku = mapOf("LAMP-1" to 5)),
        generatedImages = GeneratedImages(generated),
        products = products
    ) { at }

    // A family of a blue lamp and a red one, whose products an earlier seed saved without it
    private val color = Fixtures.attribute("color").id
    private val blue = newProduct(ProductId.random(), sku = "LAMP-2-BLU", attributes = mapOf(color to listOf("Blue")))
    private val red = newProduct(ProductId.random(), sku = "LAMP-2-RED", attributes = mapOf(color to listOf("Red")))
    private val lamps = FixtureFamily(
        sku = "LAMP-2",
        texts = mapOf("en" to ProductTextInput("Desk Lamp", "A lamp")),
        attributeKeys = listOf("color"),
        productSkus = listOf("LAMP-2-BLU", "LAMP-2-RED")
    )
    private val familyCreated = ProductFamily.create(lamps.id, lamps.texts, listOf(color), at).unwrap()
    private val newFamily = ProductFamily.applyCreate(familyCreated)
    private val blueListed = checkNotNull(newFamily.addProduct(blue.id, valuesOf("Blue"), at).unwrap())
    private val withBlue = newFamily.applyEvent(blueListed)
    private val redListed = checkNotNull(withBlue.addProduct(red.id, valuesOf("Red"), at).unwrap())
    private val blueJoined = checkNotNull(blue.joinFamily(lamps.id, valuesOf("Blue"), at).unwrap())
    private val redJoined = checkNotNull(red.joinFamily(lamps.id, valuesOf("Red"), at).unwrap())

    private fun valuesOf(value: String) = VariantValues.parse(mapOf(color to value)).unwrap()

    /** Seeds only the family, as [existing] or not at all if it's null, with its products as they're given, and gives what was saved */
    private suspend fun familySaves(existing: ProductFamily?, vararg products: Product): List<Any> {
        val saves = mutableListOf<Any>()
        coEvery { productRepository.findBySku(any()) } returns null
        products.forEach { product -> coEvery { productRepository.findBySku(product.sku) } returns product }
        coEvery { productRepository.save(any()) } answers {
            saves += firstArg<ProductEvent>()
            Ok(Unit)
        }
        coEvery { productFamilyRepository.findById(lamps.id) } returns existing
        coEvery { productFamilyRepository.save(any()) } answers {
            saves += firstArg<ProductFamilyEvent>()
            Ok(Unit)
        }
        if (existing != null) {
            coEvery { productFamilyRepository.save(familyCreated) } returns Err(ProductFamilyAlreadyExists(lamps.id))
        }
        seederOfFamily().seedShop()
        return saves
    }

    private fun seederOfFamily() =
        Seeder(
            attributeRepository,
            productRepository,
            productFamilyRepository,
            showcaseRepository,
            inventory,
            photoStore,
            productSearch,
            sweeper,
            seed = Seed(emptyList(), emptyMap(), families = listOf(lamps))
        ) { at }

    @Test
    fun `a family is saved then each product is listed and joins`() = runBlocking {
        assertEquals(
            listOf<Any>(familyCreated, blueListed, blueJoined, redListed, redJoined),
            familySaves(existing = null, blue, red)
        )
        coVerifyCalled { productSearch.buildIfNew() }
    }

    @Test
    fun `a family that an earlier seed finished is left alone`() = runBlocking {
        val family = withBlue.applyEvent(redListed)

        assertEquals(emptyList(), familySaves(family, blue.applyEvent(blueJoined), red.applyEvent(redJoined)))
    }

    @Test
    fun `a seed that stopped part way through a family is finished`() = runBlocking {
        // It stopped after the blue lamp was listed and before it joined
        assertEquals(listOf<Any>(blueJoined, redListed, redJoined), familySaves(withBlue, blue, red))
    }

    @Test
    fun `a product's values are as an admin left them`() = runBlocking {
        val navy = newProduct(blue.id, sku = "LAMP-2-BLU", attributes = mapOf(color to listOf("Navy")))

        val saves = familySaves(existing = null, navy, red)

        assertEquals(checkNotNull(newFamily.addProduct(blue.id, valuesOf("Navy"), at).unwrap()), saves[1])
    }

    @Test
    fun `a product in another family or that the family refuses is left as it is`() = runBlocking {
        val elsewhere = blue.applyEvent(checkNotNull(blue.joinFamily(ProductFamilyId.random(), valuesOf("Blue"), at).unwrap()))
        val colorless = newProduct(red.id, sku = "LAMP-2-RED")
        val sameAsBlue = newProduct(red.id, sku = "LAMP-2-RED", attributes = mapOf(color to listOf("Blue")))

        assertEquals(listOf<Any>(familyCreated), familySaves(existing = null, elsewhere, colorless))
        assertEquals(listOf<Any>(familyCreated, blueListed, blueJoined), familySaves(existing = null, blue, sameAsBlue))
    }

    @Test
    fun `a family that another node is seeding is left to it`() = runBlocking {
        val saves = mutableListOf<ProductEvent>()
        coEvery { productRepository.findBySku(blue.sku) } returns blue
        coEvery { productRepository.save(capture(saves)) } returns Ok(Unit)
        coEvery { productFamilyRepository.save(familyCreated) } returns Ok(Unit)
        coEvery { productFamilyRepository.save(blueListed) } returns
            Err(ProductFamilyVersionConflict(lamps.id, currentVersion = 1, sequenceNumber = 1))

        seederOfFamily().seedShop()

        assertEquals(emptyList(), saves)
        coVerifyCalled { productSearch.buildIfNew() }
    }

    /** A seeder of [seed], on the same mocks */
    private fun seederOf(seed: Seed) =
        Seeder(
            attributeRepository,
            productRepository,
            productFamilyRepository,
            showcaseRepository,
            inventory,
            photoStore,
            productSearch,
            sweeper,
            seed
        ) { at }

    @Test
    fun `a node that stops sweeping before a family leaves it`() = runBlocking {
        // It sweeps as it starts, and stops before the family
        every { sweeper.sweepsHere() } returnsMany listOf(true, false)

        seederOfFamily().seedShop()

        coVerifyCalled(times = 0) { productFamilyRepository.save(any()) }
    }

    @Test
    fun `a product another node saved a moment ago is left to it until this node's copy has it`() = runBlocking {
        coEvery { productRepository.save(lampCreated) } returns Err(DuplicateSku(sku("LAMP-1")))
        coEvery { productRepository.findBySku(sku("LAMP-1")) } returns null
        // The showcase is passed over, as one an earlier seed made, so the lamp isn't looked for again
        coEvery { showcaseRepository.findByName(ShowcaseName.HOME) } returns Showcase.applyCreate(showcaseCreated)

        seeder.seedShop()

        coVerifyCalled(times = 0) { photoStore.save(any(), any()) }
        coVerifyCalled(times = 0) { inventory.receiveFirst(any(), any(), any()) }
    }

    @Test
    fun `a product saved before under its ID still gets its photo and first stock`() = runBlocking {
        coEvery { productRepository.save(lampCreated) } returns Err(ProductAlreadyExists(lampId))

        seeder.seedShop()

        assertEquals(listOf<ProductEvent>(photoAdded), productSaves)
        coVerifyCalled { inventory.receiveFirst(lampId, 5, at) }
    }

    @Test
    fun `a photo another node added first is left to it`() = runBlocking {
        coEvery { productRepository.save(photoAdded) } returns Err(ProductVersionConflict(lampId, 1, 1))

        seeder.seedShop()

        coVerifyCalled { inventory.receiveFirst(lampId, 5, at) }
    }

    @Test
    fun `a family another node created a moment ago is left to it until this node's copy has it`() = runBlocking {
        coEvery { productFamilyRepository.save(familyCreated) } returns Err(ProductFamilyAlreadyExists(lamps.id))
        coEvery { productFamilyRepository.findById(lamps.id) } returns null
        coEvery { productRepository.findBySku(any()) } returns null

        seederOfFamily().seedShop()

        coVerifyCalled(times = 0) { productRepository.findBySku(any()) }
    }

    @Test
    fun `a product another node changed as it joined is left for it to finish`() = runBlocking {
        val saves = mutableListOf<Any>()
        coEvery { productRepository.findBySku(blue.sku) } returns blue
        coEvery { productRepository.findBySku(red.sku) } returns red
        coEvery { productFamilyRepository.save(any()) } answers {
            saves += firstArg<ProductFamilyEvent>()
            Ok(Unit)
        }
        coEvery { productRepository.save(any()) } answers {
            saves += firstArg<ProductEvent>()
            Ok(Unit)
        }
        coEvery { productRepository.save(blueJoined) } returns Err(ProductVersionConflict(blue.id, 1, 1))

        seederOfFamily().seedShop()

        assertEquals(listOf<Any>(familyCreated, blueListed, redListed, redJoined), saves)
    }

    /**
     * Seeding throws for the reason that starts with [expected], since only a bug in the seed or
     * the repositories could cause what [setUp] arranges
     */
    private fun assertSeedBug(expected: String, seeder: Seeder = this.seeder, setUp: () -> Unit = {}) = runBlocking {
        setUp()

        val error = assertFailsWith<IllegalStateException> { seeder.seedShop() }

        assertTrue(error.message.orEmpty().startsWith(expected), error.message)
    }

    @Test
    fun `a seed whose own data is wrong is a bug`() {
        val featuring = { featured: List<String> -> seederOf(Seed(listOf(lamp), stockBySku = emptyMap(), featuredSkus = featured)) }
        val lampWith = { sku: String, price: Long -> FixtureProduct(sku, "Lamp", "A lamp", "Lámpara", "Una lámpara", price) }
        coEvery { productRepository.findBySku(sku("NOT-SEEDED")) } returns null

        assertSeedBug("Featured SKU NOT A SKU isn't valid", featuring(listOf("NOT A SKU")))
        assertSeedBug("Featured product NOT-SEEDED isn't in the seed", featuring(listOf("NOT-SEEDED")))
        // A showcase can't show the same product twice
        assertSeedBug("The seed's featured products can't all be shown", featuring(listOf("LAMP-1", "LAMP-1")))
        assertSeedBug("Seed SKU NOT A SKU isn't valid", seederOf(Seed(listOf(lampWith("NOT A SKU", 1000)), emptyMap())))
        assertSeedBug("Seed product LAMP-1 isn't valid", seederOf(Seed(listOf(lampWith("LAMP-1", -1)), emptyMap())))
    }

    @Test
    fun `a seed family whose own data is wrong is a bug`() {
        val familyOf = { family: FixtureFamily -> seederOf(Seed(emptyList(), emptyMap(), families = listOf(family))) }
        coEvery { productFamilyRepository.save(any()) } returns Ok(Unit)
        coEvery { productRepository.findBySku(sku("NOT-SEEDED")) } returns null

        assertSeedBug(
            "Seed family LAMP-2 isn't valid",
            familyOf(FixtureFamily("LAMP-2", texts = emptyMap(), attributeKeys = listOf("color"), productSkus = emptyList()))
        )
        assertSeedBug(
            "Seed SKU NOT A SKU isn't valid",
            familyOf(FixtureFamily("LAMP-2", lamps.texts, attributeKeys = listOf("color"), productSkus = listOf("NOT A SKU")))
        )
        assertSeedBug(
            "Seed family LAMP-2's product NOT-SEEDED isn't in the seed",
            familyOf(FixtureFamily("LAMP-2", lamps.texts, attributeKeys = listOf("color"), productSkus = listOf("NOT-SEEDED")))
        )
    }

    @Test
    fun `a showcase refused for any reason but another node's is a bug`() = assertSeedBug("The home showcase couldn't be saved") {
        coEvery { showcaseRepository.save(showcaseCreated) } returns Err(ShowcaseVersionConflict(showcaseId, 0, 0))
    }

    @Test
    fun `an attribute refused for any reason but an earlier seed's is a bug`() = assertSeedBug("Seed attribute") {
        coEvery { attributeRepository.save(attributesCreated.first()) } returns Err(AttributeNotFound(attributesCreated.first().attributeId))
    }

    @Test
    fun `a product refused for any reason but an earlier seed's is a bug`() = assertSeedBug("Seed product LAMP-1 couldn't be saved") {
        coEvery { productRepository.save(lampCreated) } returns Err(ProductNotFound(lampId))
    }

    @Test
    fun `a product that was seeded but isn't there is a bug`() = assertSeedBug("Product $lampId was seeded but isn't there") {
        coEvery { productRepository.findById(lampId) } returns null
    }

    @Test
    fun `stock that can't be received is a bug`() = assertSeedBug("Seed stock for LAMP-1 couldn't be received") {
        coEvery { inventory.receiveFirst(lampId, 5, at) } returns Err(InvalidStockQuantity(5))
    }

    @Test
    fun `a photo refused for any reason but another node's change is a bug`() = assertSeedBug("Seed photos couldn't be saved on LAMP-1") {
        coEvery { productRepository.save(photoAdded) } returns Err(ProductNotFound(lampId))
    }

    @Test
    fun `a product with no room for its photo is a bug`() {
        val full = (1..Product.MAX_PHOTOS).fold(savedLamp(withPhoto = false)) { product, _ ->
            product.applyEvent(product.addPhoto(PhotoId.random(), at).unwrap())
        }

        assertSeedBug("Seed photo $placeholderId couldn't be added to LAMP-1") { coEvery { productRepository.findById(lampId) } returns full }
    }

    @Test
    fun `a generated image that isn't a photo is a bug`() {
        val directory = createTempDirectory("generated-images")
        directory.resolve("images").createDirectories().resolve("LAMP-1.png").writeBytes("Not a photo".toByteArray())

        assertSeedBug("Seed photo for LAMP-1 isn't valid", seederWith(directory))
    }

    @Test
    fun `a family refused for any reason but an earlier seed's is a bug`() = assertSeedBug("Seed family LAMP-2 couldn't be saved", seederOfFamily()) {
        coEvery { productFamilyRepository.save(familyCreated) } returns Err(ProductFamilyNotFound(lamps.id))
    }

    @Test
    fun `a family change refused for any reason but another node's is a bug`() = assertSeedBug("Seed family ${lamps.id} couldn't be changed", seederOfFamily()) {
        coEvery { productRepository.findBySku(blue.sku) } returns blue
        coEvery { productFamilyRepository.save(familyCreated) } returns Ok(Unit)
        coEvery { productFamilyRepository.save(blueListed) } returns Err(ProductFamilyNotFound(lamps.id))
    }

    @Test
    fun `a product's join refused for any reason but another node's change is a bug`() = assertSeedBug("LAMP-2-BLU couldn't join seed family", seederOfFamily()) {
        coEvery { productRepository.findBySku(blue.sku) } returns blue
        coEvery { productFamilyRepository.save(any()) } returns Ok(Unit)
        coEvery { productRepository.save(blueJoined) } returns Err(ProductNotFound(blue.id))
    }
}
