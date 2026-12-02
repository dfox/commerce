package io.dfox.commerce.shoppers

import io.dfox.commerce.api.AdminProduct
import io.dfox.commerce.api.Facet
import io.dfox.commerce.api.FacetValue
import io.dfox.commerce.api.Money
import io.dfox.commerce.api.ProductText
import io.dfox.commerce.api.Stock
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.uuid.Uuid

class PlanTest {

    private fun product(name: String, available: Int) =
        AdminProduct(
            id = Uuid.random(),
            version = 0,
            sku = name.uppercase(),
            name = name,
            description = "",
            translations = mapOf("en" to ProductText(name, ""), "es" to ProductText("$name es", "")),
            attributes = emptyList(),
            price = Money("10.00", "USD"),
            stock = Stock(onHand = available, reserved = 0, available = available),
            photos = emptyList(),
            familyId = null
        )

    // Ten products to choose from, and one sold out
    private val soldOut = product("Lamp", available = 0)
    private val catalog = Catalog(
        products = List(10) { product("Mug $it", available = 5) } + soldOut,
        facets = mapOf("en" to listOf(Facet(Uuid.random(), "Color", listOf(FacetValue("Blue", 3, picked = false)))))
    )

    private fun plans(seed: Long) = (1..500).map { index -> Plan.draw(Random(seed + index), catalog, "en") }

    @Test
    fun `the same seed draws the same plans`() {
        assertEquals(plans(seed = 42), plans(seed = 42))
    }

    @Test
    fun `a plan only chooses products that were available`() {
        val chosen = plans(seed = 42).flatMap { plan -> plan.items.map { it.productId } }.toSet()

        assertTrue(chosen.isNotEmpty())
        assertTrue(soldOut.id !in chosen)
    }

    @Test
    fun `a plans demand counts the extra one it adds to a quantity`() {
        val plan = plans(seed = 42).first { it.changeQuantity != null }
        val changed = plan.items[plan.changeQuantity!!]

        assertEquals(changed.quantity + 1, plan.demand[changed.productId])
        assertEquals(plan.items.sumOf { it.quantity } + 1, plan.demand.values.sum())
    }
}
