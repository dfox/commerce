package io.dfox.commerce.domain.catalog.product

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.published.ProductId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant

class ProductFamilyMembershipTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val familyId = ProductFamilyId.random()
    private val color = AttributeId.random()
    private val material = AttributeId.random()
    private val black = VariantValues.parse(mapOf(color to "Black")).unwrap()
    private val lead = newProduct(
        ProductId.random(),
        attributes = mapOf(color to listOf("Navy", "Blue"), material to listOf("Rope"))
    )
    private val joined = assertNotNull(lead.joinFamily(familyId, black, at).unwrap())

    @Test
    fun `a new product is in no family`() {
        assertNull(lead.familyId)
    }

    @Test
    fun `joining a family gives the product its values and keeps its other attributes`() {
        val inFamily = lead.applyEvent(joined)
        val attributes = ProductAttributes.parse(mapOf(color to listOf("Black"), material to listOf("Rope"))).unwrap()

        assertEquals(ProductJoinedFamily(lead.id, sequenceNumber = 1, createdAt = at, familyId, attributes), joined)
        assertEquals(1, inFamily.version)
        assertEquals(familyId, inFamily.familyId)
        assertEquals(attributes, inFamily.attributes)
    }

    @Test
    fun `joining the same family again changes nothing`() {
        assertNull(lead.applyEvent(joined).joinFamily(familyId, black, at).unwrap())
    }

    @Test
    fun `a product in a family cannot join another`() {
        assertEquals(
            ProductInAnotherFamily(lead.id, familyId),
            lead.applyEvent(joined).joinFamily(ProductFamilyId.random(), black, at).getError()
        )
    }

    @Test
    fun `a later change keeps the product in its family`() {
        assertEquals(familyId, lead.applyEvent(joined).withPrice(2000).familyId)
    }
}
