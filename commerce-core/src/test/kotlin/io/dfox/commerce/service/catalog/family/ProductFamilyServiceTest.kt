package io.dfox.commerce.service.catalog.family

import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.product.sku
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.mockk.every
import kotlin.test.assertIs
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.InvalidProduct
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.SkuNotFound
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.family.DuplicateVariant
import io.dfox.commerce.domain.catalog.family.FamilyProduct
import io.dfox.commerce.domain.catalog.family.InvalidProductFamilyAttributes
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyCreated
import io.dfox.commerce.domain.catalog.family.ProductFamilyEvent
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.ProductFamilyNotFound
import io.dfox.commerce.domain.catalog.family.ProductFamilyProductAdded
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.family.ProductFamilyVersionConflict
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductEvent
import io.dfox.commerce.domain.catalog.product.ProductInAnotherFamily
import io.dfox.commerce.domain.catalog.product.ProductNotFound
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.service.ServiceLog
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.AttributesNotFound
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.FamilyRefused
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.InvalidValues
import io.dfox.commerce.service.catalog.family.ProductFamilyServiceError.ProductRefused
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.Required
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.time.Instant

class ProductFamilyServiceTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val familyRepository = mockk<ProductFamilyRepository>()
    private val productRepository = mockk<ProductRepository>()
    private val attributeRepository = mockk<AttributeRepository>()
    private val serviceLog = mockk<ServiceLog>(relaxed = true)
    private val service = ProductFamilyService(familyRepository, productRepository, attributeRepository, serviceLog) { at }

    private val texts = mapOf("en" to ProductTextInput("Dog Lead", "A lead"))
    private val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
    private val family = ProductFamily.applyCreate(
        ProductFamily.create(ProductFamilyId.random(), texts, listOf(color.id), at).unwrap()
    )
    private val lead = newProduct(ProductId.random(), "Dog Lead, Black")
    private val otherLead = newProduct(ProductId.random(), "Dog Lead, Red")
    private val variant = NewVariant(
        sku = "LEAD-RED",
        texts = mapOf("en" to ProductTextInput("Dog Lead, Red", "A lead")),
        attributes = emptyMap(),
        price = cents(1200),
        values = mapOf(color.id to "Red")
    )
    private val newLeadCreated = Product.create(
        ProductId.random(),
        variant.sku,
        variant.texts,
        attributes = mapOf(color.id to listOf("Red")),
        variant.price,
        createdAt = at
    ).unwrap()
    private val newLead = Product.applyCreate(newLeadCreated)
    private val given = mapOf(color.id to "Black")
    private val black = VariantValues.parse(given).unwrap()
    private val listed = ProductFamilyProductAdded(family.id, sequenceNumber = 1, createdAt = at, lead.id, black)

    // Version 1, listing the lead as black
    private val withLead = family.applyEvent(listed)
    private val joined = assertNotNull(lead.joinFamily(family.id, black, at).unwrap())

    // Every event saved, of either aggregate, in order
    private val saves = mutableListOf<Any>()

    init {
        coEvery { familyRepository.findById(any()) } returns null
        coEvery { familyRepository.findById(family.id) } returns family
        coEvery { familyRepository.save(any()) } answers {
            saves += firstArg<ProductFamilyEvent>()
            Ok(Unit)
        }
        coEvery { productRepository.findById(any()) } returns null
        stored(lead)
        stored(otherLead)
        coEvery { productRepository.save(any()) } answers {
            saves += firstArg<ProductEvent>()
            Ok(Unit)
        }
        coEvery { productRepository.findByIds(any()) } answers {
            firstArg<Set<ProductId>>().mapNotNull { id -> listOf(lead, otherLead, newLead).find { it.id == id } }.associateBy { it.id }
        }
        every { productRepository.newId(sku("LEAD-RED")) } returns newLead.id
        coEvery { productRepository.findBySku(any()) } returns null
        coEvery { productRepository.findBySku(lead.sku) } returns lead
        coEvery { attributeRepository.findByIds(setOf(color.id)) } returns mapOf(color.id to color)
    }

    /** [product] is what the repository then has */
    private fun stored(product: Product) {
        coEvery { productRepository.findById(product.id) } returns product
    }

    /** [family] is what the repository then has */
    private fun stored(family: ProductFamily) {
        coEvery { familyRepository.findById(family.id) } returns family
    }

    private suspend fun assertRefused(expected: ProductFamilyServiceError, actual: ProductFamilyServiceError?) {
        assertEquals(expected, actual)
        coVerifyCalled { serviceLog.recordError(expected) }
    }

    @Test
    fun testCreatesAFamilyOfAttributesThatExist() = runBlocking {
        val created = service.create(texts, listOf(color.id)).unwrap().family

        assertEquals(listOf<Any>(ProductFamilyCreated(created.id, at, family.translations, listOf(color.id))), saves)
        assertEquals(0, created.version)
    }

    @Test
    fun testAFamilyOfAnAttributeThatDoesNotExistIsRefused() = runBlocking {
        val missing = AttributeId.random()
        coEvery { attributeRepository.findByIds(setOf(color.id, missing)) } returns mapOf(color.id to color)

        assertRefused(AttributesNotFound(setOf(missing)), service.create(texts, listOf(color.id, missing)).getError())
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAnInvalidFamilyIsRefused() = runBlocking {
        assertRefused(
            FamilyRefused(InvalidProductFamilyAttributes(emptyList(), ProductFamily.MAX_ATTRIBUTES)),
            service.create(texts, emptyList()).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAddingAProductSavesTheFamilyThenTheProduct() = runBlocking {
        val added = service.addProduct(family.id, version = 0, lead.id, given).unwrap().family

        assertEquals(listOf<Any>(listed, joined), saves)
        assertEquals(listOf(FamilyProduct(lead.id, black)), added.products)
    }

    @Test
    fun testAddingAProductAgainFinishesWhatStoppedAfterTheFamilysSave() = runBlocking {
        stored(withLead)

        assertEquals(withLead, service.addProduct(family.id, version = 1, lead.id, given).unwrap().family)
        assertEquals(listOf<Any>(joined), saves)
    }

    @Test
    fun testAddingAProductThatIsInTheFamilyChangesNothing() = runBlocking {
        stored(withLead)
        stored(lead.applyEvent(joined))

        assertEquals(withLead, service.addProduct(family.id, version = 1, lead.id, given).unwrap().family)
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testASecondProductWithTheSameValuesIsRefusedAndDoesNotJoin() = runBlocking {
        stored(withLead)

        assertRefused(
            FamilyRefused(DuplicateVariant(family.id, lead.id, black)),
            service.addProduct(family.id, version = 1, otherLead.id, given).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAProductInAnotherFamilyIsRefused() = runBlocking {
        val otherFamily = ProductFamilyId.random()
        stored(lead.applyEvent(assertNotNull(lead.joinFamily(otherFamily, black, at).unwrap())))

        assertRefused(
            ProductRefused(ProductInAnotherFamily(lead.id, otherFamily)),
            service.addProduct(family.id, version = 0, lead.id, given).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAFamilyStopsListingAProductThatJoinedAnotherAfterItWasListed() = runBlocking {
        val otherFamily = ProductFamilyId.random()
        stored(withLead)
        stored(lead.applyEvent(assertNotNull(lead.joinFamily(otherFamily, black, at).unwrap())))

        assertRefused(
            ProductRefused(ProductInAnotherFamily(lead.id, otherFamily)),
            service.addProduct(family.id, version = 1, lead.id, given).getError()
        )
        assertEquals(listOf<Any>(withLead.removeProduct(lead.id, at).unwrap()), saves)
    }

    @Test
    fun testAProductThatChangedSinceItWasReadIsLeftListedForAnotherTry() = runBlocking {
        val conflict = ProductVersionConflict(lead.id, currentVersion = 1, sequenceNumber = 1)
        coEvery { productRepository.save(joined) } returns Err(conflict)

        assertRefused(ProductRefused(conflict), service.addProduct(family.id, version = 0, lead.id, given).getError())
        assertEquals(listOf<Any>(listed), saves)
    }

    @Test
    fun testAProductDoesNotJoinWhenTheFamilysSaveIsRefused() = runBlocking {
        val conflict = ProductFamilyVersionConflict(family.id, currentVersion = 1, sequenceNumber = 1)
        coEvery { familyRepository.save(listed) } returns Err(conflict)

        assertRefused(FamilyRefused(conflict), service.addProduct(family.id, version = 0, lead.id, given).getError())
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAStaleChangeIsRefused() = runBlocking {
        stored(withLead)

        assertRefused(
            FamilyRefused(ProductFamilyVersionConflict(family.id, currentVersion = 1, sequenceNumber = 1)),
            service.addProduct(family.id, version = 0, otherLead.id, mapOf(color.id to "Red")).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAnUnknownFamilyOrProductIsNotFound() = runBlocking {
        val unknownFamily = ProductFamilyId.random()
        val unknownProduct = ProductId.random()

        assertRefused(
            FamilyRefused(ProductFamilyNotFound(unknownFamily)),
            service.addProduct(unknownFamily, version = 0, lead.id, given).getError()
        )
        assertRefused(
            ProductRefused(ProductNotFound(unknownProduct)),
            service.addProduct(family.id, version = 0, unknownProduct, given).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testInvalidValuesAreRefused() = runBlocking {
        assertRefused(
            InvalidValues(listOf(FieldInvalid(color.id.toString(), Required))),
            service.addProduct(family.id, version = 0, lead.id, mapOf(color.id to " ")).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testFindGivesTheFamilyWithItsProductsAndAttributesOrIsNotFound() = runBlocking {
        val unknown = ProductFamilyId.random()
        stored(withLead)

        assertEquals(ProductFamilyView(withLead, listOf(lead), mapOf(color.id to color)), service.find(family.id).unwrap())
        assertRefused(FamilyRefused(ProductFamilyNotFound(unknown)), service.find(unknown).getError())
    }

    @Test
    fun testAFamilyIsMadeFromAProductWithItsTextAndTheProductInIt() = runBlocking {
        val made = service.createFrom(lead.id, given).unwrap().family

        val created = ProductFamilyCreated(made.id, at, lead.translations, listOf(color.id))
        assertEquals(
            listOf<Any>(
                created,
                ProductFamilyProductAdded(made.id, sequenceNumber = 1, createdAt = at, lead.id, black),
                assertNotNull(lead.joinFamily(made.id, black, at).unwrap())
            ),
            saves
        )
    }

    @Test
    fun testAFamilyIsNotMadeFromAProductInOne() = runBlocking {
        stored(lead.applyEvent(joined))

        assertRefused(ProductRefused(ProductInAnotherFamily(lead.id, family.id)), service.createFrom(lead.id, given).getError())
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAProductIsAddedByItsSku() = runBlocking {
        assertEquals(withLead, service.addProductWithSku(family.id, version = 0, lead.sku.value, given).unwrap().family)
        assertEquals(listOf<Any>(listed, joined), saves)
    }

    @Test
    fun testASkuNoProductHasIsRefused() = runBlocking {
        assertRefused(SkuNotFound("NONE"), service.addProductWithSku(family.id, version = 0, "NONE", given).getError())
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testANewVariantIsSavedThenListedThenJoins() = runBlocking {
        val red = VariantValues.parse(variant.values).unwrap()

        val added = service.addNewProduct(family.id, version = 0, variant).unwrap()

        assertEquals(listOf(newLead), added.products)
        assertEquals(
            listOf<Any>(
                newLeadCreated,
                ProductFamilyProductAdded(family.id, sequenceNumber = 1, createdAt = at, newLead.id, red),
                assertNotNull(newLead.joinFamily(family.id, red, at).unwrap())
            ),
            saves
        )
    }

    @Test
    fun testAVariantWhoseValuesTheFamilyRefusesIsNotMade() = runBlocking {
        stored(withLead)

        assertRefused(
            FamilyRefused(DuplicateVariant(family.id, lead.id, black)),
            service.addNewProduct(family.id, version = 1, variant.copy(values = given)).getError()
        )
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testAnInvalidOrTakenVariantIsRefusedAndNotListed() = runBlocking {
        coEvery { productRepository.save(newLeadCreated) } returns Err(DuplicateSku(newLeadCreated.sku))

        assertRefused(ProductRefused(DuplicateSku(newLeadCreated.sku)), service.addNewProduct(family.id, version = 0, variant).getError())
        val _ = assertIs<InvalidProduct>(service.addNewProduct(family.id, version = 0, variant.copy(texts = emptyMap())).getError())
        assertEquals(emptyList(), saves)
    }

    @Test
    fun testUpdatingTheTextSavesItAndTheSameTextSavesNothing() = runBlocking {
        val renamed = mapOf("en" to ProductTextInput("Rope Lead", "A lead"))
        val event = assertNotNull(family.updateText(renamed, at).unwrap())

        assertEquals(family, service.updateText(family.id, version = 0, texts).unwrap().family)
        assertEquals(family.applyEvent(event), service.updateText(family.id, version = 0, renamed).unwrap().family)
        assertEquals(listOf<Any>(event), saves)
    }

    @Test
    fun testChangingAttributesTakesEachProductsOwnValues() = runBlocking {
        val size = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Size"), at).unwrap())
        val sized = newProduct(lead.id, attributes = mapOf(size.id to listOf("M")))
        stored(withLead)
        coEvery { productRepository.findByIds(setOf(lead.id)) } returns mapOf(lead.id to sized)
        coEvery { attributeRepository.findByIds(setOf(color.id, size.id)) } returns mapOf(color.id to color, size.id to size)

        val changed = service.changeAttributes(family.id, version = 1, listOf(color.id, size.id)).unwrap().family

        assertEquals(VariantValues.parse(mapOf(color.id to "Black", size.id to "M")).unwrap(), changed.valuesOf(lead.id))
        assertEquals(1, saves.size)
    }

    @Test
    fun testChangingToAnAttributeThatDoesNotExistIsRefused() = runBlocking {
        val missing = AttributeId.random()
        coEvery { attributeRepository.findByIds(setOf(missing)) } returns emptyMap()

        assertRefused(AttributesNotFound(setOf(missing)), service.changeAttributes(family.id, version = 0, listOf(missing)).getError())
        assertEquals(emptyList(), saves)
    }
}
