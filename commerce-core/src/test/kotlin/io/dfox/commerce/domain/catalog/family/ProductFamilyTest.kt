package io.dfox.commerce.domain.catalog.family

import io.dfox.commerce.domain.catalog.product.ProductAttributes
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant

class ProductFamilyTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val id = ProductFamilyId.random()
    private val color = AttributeId.random()
    private val size = AttributeId.random()
    private val lead = ProductId.random()
    private val otherLead = ProductId.random()
    private val texts = mapOf("en" to ProductTextInput("Dog Lead", "A lead"))
    private val translations = ProductTranslations.parse(texts).unwrap()
    private val created = ProductFamily.create(id, texts, listOf(color), at).unwrap()
    private val family = ProductFamily.applyCreate(created)

    private val black = values("Black")
    private val red = values("Red")
    private val blackAdded = ProductFamilyProductAdded(id, sequenceNumber = 1, createdAt = at, lead, black)

    // Version 1, listing the lead as black
    private val withBlack = family.applyEvent(blackAdded)

    private fun values(value: String): VariantValues = VariantValues.parse(mapOf(color to value)).unwrap()

    @Test
    fun `a new family has its text and attributes and no products`() {
        assertEquals(ProductFamilyCreated(id, at, translations, listOf(color)), created)
        assertEquals(0, family.version)
        assertEquals(at, family.createdAt)
        assertEquals(translations, family.translations)
        assertEquals(listOf(color), family.attributes)
        assertEquals(emptyList(), family.products)
    }

    @Test
    fun `a family needs text in the default language`() {
        val error = ProductFamily.create(id, emptyMap(), listOf(color), at).getError()

        assertEquals(1, assertIs<InvalidProductFamilyText>(error).errors.size)
    }

    @Test
    fun `a family needs at least one attribute each once and no more than the limit`() {
        listOf(emptyList(), listOf(color, color), List(ProductFamily.MAX_ATTRIBUTES + 1) { AttributeId.random() }).forEach { attributes ->
            assertEquals(
                InvalidProductFamilyAttributes(attributes, ProductFamily.MAX_ATTRIBUTES),
                ProductFamily.create(id, texts, attributes, at).getError()
            )
        }
    }

    @Test
    fun `an added product is listed after the others with its values`() {
        assertEquals(blackAdded, family.addProduct(lead, black, at).unwrap())

        val both = withBlack.applyEvent(assertNotNull(withBlack.addProduct(otherLead, red, at).unwrap()))

        assertEquals(2, both.version)
        assertEquals(listOf(FamilyProduct(lead, black), FamilyProduct(otherLead, red)), both.products)
        assertEquals(red, both.valuesOf(otherLead))
    }

    @Test
    fun `two products cannot have the same values`() {
        assertEquals(DuplicateVariant(id, lead, black), withBlack.addProduct(otherLead, black, at).getError())
    }

    @Test
    fun `products that share only some values are different`() {
        val hoodies = ProductFamily.applyCreate(ProductFamily.create(id, texts, listOf(color, size), at).unwrap())
        val blackM = VariantValues.parse(mapOf(color to "Black", size to "M")).unwrap()
        val blackL = VariantValues.parse(mapOf(color to "Black", size to "L")).unwrap()
        val withM = hoodies.applyEvent(assertNotNull(hoodies.addProduct(lead, blackM, at).unwrap()))

        assertEquals(blackL, withM.addProduct(otherLead, blackL, at).unwrap()?.values)
    }

    @Test
    fun `adding a product again with the same values changes nothing`() {
        assertNull(withBlack.addProduct(lead, black, at).unwrap())
    }

    @Test
    fun `adding a product again with other values is refused`() {
        assertEquals(ProductAlreadyInFamily(id, lead, black), withBlack.addProduct(lead, red, at).getError())
    }

    @Test
    fun `a product needs a value for each attribute and no other`() {
        listOf(emptyMap(), mapOf(size to "M"), mapOf(color to "Red", size to "M")).forEach { given ->
            assertEquals(
                VariantAttributesMismatch(id, listOf(color), given.keys),
                withBlack.addProduct(otherLead, VariantValues.parse(given).unwrap(), at).getError()
            )
        }
    }

    @Test
    fun `a full family takes no more products`() {
        val full = (1..ProductFamily.MAX_PRODUCTS).fold(family) { current, number ->
            current.applyEvent(assertNotNull(current.addProduct(ProductId.random(), values("Color $number"), at).unwrap()))
        }

        assertEquals(ProductFamilyFull(id, ProductFamily.MAX_PRODUCTS), full.addProduct(lead, black, at).getError())
    }

    @Test
    fun `a product is in the family only when both say so`() {
        val product = newProduct(lead)
        val joined = product.applyEvent(assertNotNull(product.joinFamily(id, black, at).unwrap()))

        assertTrue(withBlack.has(joined))
        assertFalse(withBlack.has(product))
        assertFalse(family.has(joined))
    }

    @Test
    fun `a removed product frees its values`() {
        val removed = withBlack.removeProduct(lead, at).unwrap()
        assertEquals(ProductFamilyProductRemoved(id, sequenceNumber = 2, createdAt = at, lead), removed)

        val without = withBlack.applyEvent(removed)

        assertNull(without.valuesOf(lead))
        assertEquals(black, without.addProduct(otherLead, black, at).unwrap()?.values)
    }

    @Test
    fun `a product that is not listed cannot be removed`() {
        assertEquals(ProductNotInFamily(id, otherLead), withBlack.removeProduct(otherLead, at).getError())
    }

    @Test
    fun `updating the text keeps the products`() {
        val renamed = mapOf("en" to ProductTextInput("Rope Lead", "A lead"))
        val event = assertNotNull(withBlack.updateText(renamed, at).unwrap())
        val updated = withBlack.applyEvent(event)

        assertEquals(ProductFamilyTextUpdated(id, sequenceNumber = 2, createdAt = at, ProductTranslations.parse(renamed).unwrap()), event)
        assertEquals("Rope Lead", updated.translations.defaultText().name)
        assertEquals(withBlack.products, updated.products)
    }

    @Test
    fun `updating the text to what it is changes nothing`() {
        assertNull(withBlack.updateText(texts, at).unwrap())
    }

    @Test
    fun `invalid text is refused`() {
        val _ = assertIs<InvalidProductFamilyText>(withBlack.updateText(emptyMap(), at).getError())
    }

    @Test
    fun `changed values replace the products in its place`() {
        val both = withBlack.applyEvent(assertNotNull(withBlack.addProduct(otherLead, red, at).unwrap()))
        val event = assertNotNull(both.changeValues(lead, values("Navy"), at).unwrap())

        assertEquals(ProductFamilyValuesChanged(id, sequenceNumber = 3, createdAt = at, lead, values("Navy")), event)
        assertEquals(
            listOf(FamilyProduct(lead, values("Navy")), FamilyProduct(otherLead, red)),
            both.applyEvent(event).products
        )
    }

    @Test
    fun `values cannot become another products or be for other attributes`() {
        val both = withBlack.applyEvent(assertNotNull(withBlack.addProduct(otherLead, red, at).unwrap()))
        val medium = VariantValues.parse(mapOf(size to "M")).unwrap()

        assertEquals(DuplicateVariant(id, otherLead, red), both.changeValues(lead, red, at).getError())
        assertEquals(VariantAttributesMismatch(id, listOf(color), setOf(size)), both.changeValues(lead, medium, at).getError())
        assertEquals(ProductNotInFamily(id, otherLead), withBlack.changeValues(otherLead, red, at).getError())
    }

    @Test
    fun `changing values to what they are changes nothing`() {
        assertNull(withBlack.changeValues(lead, black, at).unwrap())
    }

    @Test
    fun `an added attribute's values are each product's own and the rest are the family's`() {
        // The product's own color is out of step, so the family's stays
        val own = ProductAttributes.parse(mapOf(color to listOf("Navy"), size to listOf("M"))).unwrap()
        val event = assertNotNull(withBlack.changeAttributes(listOf(size, color), mapOf(lead to own), at).unwrap())
        val expected = listOf(FamilyProduct(lead, VariantValues.parse(mapOf(color to "Black", size to "M")).unwrap()))

        assertEquals(ProductFamilyAttributesChanged(id, sequenceNumber = 2, createdAt = at, listOf(size, color), expected), event)
        assertEquals(listOf(size, color), withBlack.applyEvent(event).attributes)
        assertEquals(expected, withBlack.applyEvent(event).products)
    }

    @Test
    fun `an added attribute needs exactly one value of each product`() {
        listOf(emptyList(), listOf("M", "L")).forEach { values ->
            val own = ProductAttributes.parse(mapOf(size to values)).unwrap()
            assertEquals(
                VariantValuesMissing(id, lead, setOf(size)),
                withBlack.changeAttributes(listOf(color, size), mapOf(lead to own), at).getError()
            )
        }
    }

    @Test
    fun `an attribute cannot be removed if it's what sets two products apart`() {
        val hoodies = ProductFamily.applyCreate(ProductFamily.create(id, texts, listOf(color, size), at).unwrap())
        val withBoth = listOf(lead to "M", otherLead to "L").fold(hoodies) { current, (product, sizeValue) ->
            val values = VariantValues.parse(mapOf(color to "Black", size to sizeValue)).unwrap()
            current.applyEvent(assertNotNull(current.addProduct(product, values, at).unwrap()))
        }

        assertEquals(DuplicateVariant(id, lead, black), withBoth.changeAttributes(listOf(color), emptyMap(), at).getError())
        assertEquals(listOf(size), withBoth.changeAttributes(listOf(size), emptyMap(), at).unwrap()?.attributes)
    }

    @Test
    fun `changing attributes to what they are or to an invalid list is no change`() {
        assertNull(withBlack.changeAttributes(listOf(color), emptyMap(), at).unwrap())
        assertEquals(
            InvalidProductFamilyAttributes(emptyList(), ProductFamily.MAX_ATTRIBUTES),
            withBlack.changeAttributes(emptyList(), emptyMap(), at).getError()
        )
    }

    @Test
    fun `replay gives the family as its events leave it`() {
        assertNull(ProductFamily.replay(emptyList()))
        assertEquals(withBlack, ProductFamily.replay(listOf(created, blackAdded)))
    }

    @Test
    fun `a history that does not start with its creation is corrupt`() {
        val _ = assertFailsWith<IllegalStateException> { ProductFamily.replay(listOf(blackAdded)) }
    }

    @Test
    fun `an event that is not next or is another family's cannot be applied`() {
        val _ = assertFailsWith<IllegalStateException> { withBlack.applyEvent(blackAdded) }
        val _ = assertFailsWith<IllegalStateException> { family.applyEvent(blackAdded.copy(familyId = ProductFamilyId.random())) }
        val _ = assertFailsWith<IllegalStateException> { family.applyEvent(created) }
    }

    @Test
    fun `a stored family that breaks its rules cannot be restored`() {
        fun restore(
            version: Int = 1,
            attributes: List<AttributeId> = listOf(color),
            products: List<FamilyProduct> = emptyList()
        ) =
            ProductFamily.restore(
                id,
                version,
                createdAt = at,
                translations,
                attributes,
                products
            )

        val _ = assertFailsWith<IllegalArgumentException> { restore(version = -1) }
        val _ = assertFailsWith<IllegalArgumentException> { restore(attributes = emptyList()) }
        val _ = assertFailsWith<IllegalArgumentException> {
            restore(products = listOf(FamilyProduct(lead, black), FamilyProduct(otherLead, black)))
        }
        val _ = assertFailsWith<IllegalArgumentException> {
            restore(products = listOf(FamilyProduct(lead, black), FamilyProduct(lead, red)))
        }
        val _ = assertFailsWith<IllegalArgumentException> { restore(attributes = listOf(size), products = listOf(FamilyProduct(lead, black))) }
        val _ = assertFailsWith<IllegalArgumentException> {
            restore(products = List(ProductFamily.MAX_PRODUCTS + 1) { i -> FamilyProduct(ProductId.random(), values("Shade $i")) })
        }
    }
}
