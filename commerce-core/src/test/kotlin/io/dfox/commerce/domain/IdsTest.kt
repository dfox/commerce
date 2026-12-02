package io.dfox.commerce.domain

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.validation.InvalidUuid
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.uuid.Uuid

class IdsTest {

    private val string = "9044d7c4-7bea-4370-b9a5-cb6461b67ca2"
    private val uuid = Uuid.parse(string)

    @Test
    fun `of parses a UUID`() {
        assertEquals(CartId(uuid), CartId.of(string).unwrap())
        assertEquals(ProductId(uuid), ProductId.of(string).unwrap())
        assertEquals(ReservationId(uuid), ReservationId.of(string).unwrap())
        assertEquals(OrderId(uuid), OrderId.of(string).unwrap())
    }

    @Test
    fun `of rejects what is not a UUID`() {
        val expected = InvalidUuid("not a uuid")

        assertEquals(expected, CartId.of("not a uuid").getError())
        assertEquals(expected, ProductId.of("not a uuid").getError())
        assertEquals(expected, ReservationId.of("not a uuid").getError())
        assertEquals(expected, OrderId.of("not a uuid").getError())
    }

    @Test
    fun `to string is the bare UUID`() {
        assertEquals(string, CartId(uuid).toString())
        assertEquals(string, ProductId(uuid).toString())
        assertEquals(string, ReservationId(uuid).toString())
        assertEquals(string, OrderId(uuid).toString())
    }
}
