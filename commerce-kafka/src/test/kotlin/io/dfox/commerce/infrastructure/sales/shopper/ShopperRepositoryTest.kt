package io.dfox.commerce.infrastructure.sales.shopper

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.shopper.*
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import io.dfox.commerce.infrastructure.messaging.events
import io.dfox.commerce.infrastructure.messaging.kafka.TestLogs
import io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper.StreamsShopperRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.time.Instant

class ShopperRepositoryTest {

    private val logs = TestLogs()
    private val aggregates = logs.aggregates()

    @AfterTest
    fun closeLogs() = logs.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val shoppers = logs.log(TopicSpecs.shoppers)
    private val repository = StreamsShopperRepository(aggregates)
    private val shopperId = ShopperId.random()
    private val firstCart = CartId.random()
    private val secondCart = CartId.random()

    @Test
    fun `find returns null for an unknown shopper`() = runBlocking {
        assertNull(repository.findShopper(ShopperId.random()))
    }

    @Test
    fun `find reflects saved events which reach the topic`() = runBlocking {
        repository.save(Shopper.create(shopperId, firstCart, at)).unwrap()
        repository.save(ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = at, secondCart)).unwrap()

        assertEquals(secondCart, repository.findShopper(shopperId)?.cartId)
        assertEquals(1, repository.findShopper(shopperId)?.version)
        assertEquals(2, shoppers.events().size)
    }

    @Test
    fun `find keeps the carts waiting to be merged`() = runBlocking {
        repository.save(Shopper.create(shopperId, firstCart, at)).unwrap()
        repository.save(ShopperCartReceived(shopperId, sequenceNumber = 1, createdAt = at, secondCart, opened = true)).unwrap()

        assertEquals(secondCart, repository.findShopper(shopperId)?.cartId)
        assertEquals(listOf(firstCart), repository.findShopper(shopperId)?.waiting)
    }

    @Test
    fun `save refuses a stale change, a second creation and a change to no shopper`() = runBlocking {
        repository.save(Shopper.create(shopperId, firstCart, at)).unwrap()
        repository.save(ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = at, secondCart)).unwrap()

        assertEquals(
            ShopperVersionConflict(shopperId, currentVersion = 1, sequenceNumber = 1),
            repository.save(ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = at, firstCart)).getError()
        )
        assertEquals(ShopperAlreadyExists(shopperId), repository.save(Shopper.create(shopperId, secondCart, at)).getError())
        val unknown = ShopperId.random()
        assertEquals(
            ShopperNotFound(unknown),
            repository.save(ShopperCartChanged(unknown, sequenceNumber = 1, createdAt = at, firstCart)).getError()
        )
    }
}
