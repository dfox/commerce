package io.dfox.commerce.infrastructure.sales.shopper

import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.Cart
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
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.hours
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
        repository.save(Shopper.create(shopperId, firstCart, at, signedIn = false)).unwrap()
        repository.save(ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = at, secondCart)).unwrap()

        assertEquals(secondCart, repository.findShopper(shopperId)?.cartId)
        assertEquals(1, repository.findShopper(shopperId)?.version)
        assertEquals(2, shoppers.events().size)
    }

    @Test
    fun `find keeps the carts waiting to be merged`() = runBlocking {
        repository.save(Shopper.create(shopperId, firstCart, at, signedIn = false)).unwrap()
        repository.save(ShopperCartReceived(shopperId, sequenceNumber = 1, createdAt = at, secondCart, opened = true)).unwrap()

        assertEquals(secondCart, repository.findShopper(shopperId)?.cartId)
        assertEquals(listOf(firstCart), repository.findShopper(shopperId)?.waiting)
    }

    @Test
    fun `save refuses a stale change, a second creation and a change to no shopper`() = runBlocking {
        repository.save(Shopper.create(shopperId, firstCart, at, signedIn = false)).unwrap()
        repository.save(ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = at, secondCart)).unwrap()

        assertEquals(
            ShopperVersionConflict(shopperId, currentVersion = 1, sequenceNumber = 1),
            repository.save(ShopperCartChanged(shopperId, sequenceNumber = 1, createdAt = at, firstCart)).getError()
        )
        assertEquals(ShopperAlreadyExists(shopperId), repository.save(Shopper.create(shopperId, secondCart, at, signedIn = false)).getError())
        val unknown = ShopperId.random()
        assertEquals(
            ShopperNotFound(unknown),
            repository.save(ShopperCartChanged(unknown, sequenceNumber = 1, createdAt = at, firstCart)).getError()
        )
    }

    @Test
    fun `a shopper who leaves is removed, with whether they signed in kept until then, and their ID can't be made again`() = runBlocking {
        repository.save(Shopper.create(shopperId, firstCart, at, signedIn = true)).unwrap()
        assertEquals(true, repository.findShopper(shopperId)?.signedIn)

        repository.save(ShopperLeft(shopperId, sequenceNumber = 1, createdAt = at, firstCart)).unwrap()

        assertNull(repository.findShopper(shopperId))
        assertEquals(2, shoppers.events().size)
        assertEquals(ShopperRemoved(shopperId), repository.save(Shopper.create(shopperId, secondCart, at, signedIn = false)).getError())
    }

    /** Saves a new shopper with a cart of their own, made at [createdAt] */
    private suspend fun saveShopper(createdAt: Instant, signedIn: Boolean = false): ShopperId {
        val id = ShopperId.random()
        repository.save(Shopper.create(id, cartId = CartId.random(), createdAt = createdAt, signedIn = signedIn)).unwrap()
        return id
    }

    @Test
    fun `find due returns anonymous shoppers left long enough longest unchanged first`() = runBlocking {
        val newer = saveShopper(createdAt = at + 2.hours)
        val older = saveShopper(createdAt = at + 1.hours)
        val _ = saveShopper(createdAt = at, signedIn = true)
        val _ = saveShopper(createdAt = at + 3.hours)

        val due = repository.findDue(at + 2.hours + Cart.EXPIRES_AFTER, after = null, size = 10)

        assertEquals(listOf(older, newer), due.items.map { it.id })
        assertNull(due.next)
    }

    @Test
    fun `find due pages through the due shoppers`() = runBlocking {
        val ids = (1..3).map { hour -> saveShopper(createdAt = at + hour.hours) }
        val dueAt = at + 3.hours + Cart.EXPIRES_AFTER

        val first = repository.findDue(dueAt, after = null, size = 2)
        val second = repository.findDue(dueAt, after = first.next, size = 2)

        assertEquals(ids.take(2), first.items.map { it.id })
        assertEquals(ids.drop(2), second.items.map { it.id })
        assertNull(second.next)
    }

    @Test
    fun `a shopper who changes is due again only after they've gone unchanged as long, and one who leaves isn't due`() = runBlocking {
        val changed = saveShopper(createdAt = at)
        val left = saveShopper(createdAt = at)
        repository.save(ShopperCartChanged(changed, sequenceNumber = 1, createdAt = at + 1.hours, cartId = secondCart)).unwrap()
        val leftCart = assertNotNull(repository.findShopper(left)).cartId
        repository.save(ShopperLeft(left, sequenceNumber = 1, createdAt = at, cartId = leftCart)).unwrap()

        assertEquals(emptyList(), repository.findDue(at + Cart.EXPIRES_AFTER, after = null, size = 10).items)
        assertEquals(listOf(changed), repository.findDue(at + 1.hours + Cart.EXPIRES_AFTER, after = null, size = 10).items.map { it.id })
    }
}
