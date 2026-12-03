package io.dfox.commerce.service

import io.dfox.commerce.domain.sales.shopper.ShopperId
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ActorTest {

    @Test
    fun `each kind of actor is read back as it was written`() {
        val shopperId = ShopperId.random()
        val actors = listOf(Actor.Shopper(shopperId), Actor.Admin("f3c1"), Actor.Visitor, Actor.Process("cart-expiry"))

        assertEquals(
            listOf("shopper:$shopperId", "admin:f3c1", "visitor", "process:cart-expiry"),
            actors.map { it.toString() }
        )
        assertEquals(actors, actors.map { actor -> Actor.parse(actor.toString()) })
    }

    @Test
    fun `an admin's ID may hold a colon since only the first separates the kind`() {
        assertEquals(Actor.Admin("service-account:commerce-shoppers"), Actor.parse("admin:service-account:commerce-shoppers"))
    }

    @Test
    fun `text that names no actor is not read`() {
        listOf("", "visitor:1", "robot:1", "admin:", "admin", "shopper:not-a-uuid").forEach { text ->
            assertNull(Actor.parse(text), text)
        }
    }
}
