package io.dfox.commerce.infrastructure.messaging

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartItemAdded
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.infrastructure.messaging.SaveTimings.Step
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlin.time.Instant

/** What every repository saved to a topic shares, tried on carts */
class EventSourcedRepositoryTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val cartId = CartId.random()
    private val carts = servers.log(TopicSpecs.carts)

    private fun added(sequenceNumber: Int) =
        CartItemAdded(
            id = cartId,
            sequenceNumber,
            createdAt = at,
            productId = ProductId.random(),
            productVersion = 0,
            quantity = 1
        )

    @Test
    fun testARepositoryStartsFromWhatItsTopicHolds() = runBlocking {
        // Each with a store of its own, so each starts with an empty copy, as after a restart
        EventSourcedCartRepository(storeIn(carts), servers.newStore()).save(Cart.create(cartId, at)).unwrap()
        EventSourcedCartRepository(storeIn(carts), servers.newStore()).save(added(1)).unwrap()

        assertEquals(1, EventSourcedCartRepository(storeIn(carts), servers.newStore()).findCart(cartId)?.version)
    }

    @Test
    fun testASaveRecordsHowLongEachOfItsStepsTook() = runBlocking {
        val timings = SaveTimings()
        val repository = EventSourcedCartRepository(AggregateLog(carts, timings = timings), servers.store)
        repository.save(Cart.create(cartId, at)).unwrap()

        val table = timings.take()

        val steps = listOf(Step.LOCK, Step.WRITE, Step.PROJECTION, Step.TURN, Step.RUN, Step.READ_TOPIC, Step.APPLY, Step.WRITE_STORE)
        steps.forEach { step ->
            assertTrue(table.lines().any { line -> line.startsWith("${carts.name} ") && step.label in line }, "${step.label} in\n$table")
        }
    }

    @Test
    fun testAnEventThatLandedWithoutAConfirmationIsFoundOnTheNextRead() = runBlocking {
        val repository = EventSourcedCartRepository(storeIn(FailingLog(carts, lands = true)), servers.store)
        val _ = assertFailsWith<IllegalStateException> { repository.save(Cart.create(cartId, at)) }

        // The copy wasn't changed, but the cart is read again from the topic, which has it
        assertEquals(0, repository.findCart(cartId)?.version)
        assertEquals(CartVersionConflict(cartId, 0, 0), repository.save(added(0)).getError())
        repository.save(added(1)).unwrap()
    }

    @Test
    fun testAnEventThatNeverLandedLeavesTheAggregateAsItWas() = runBlocking {
        val repository = EventSourcedCartRepository(storeIn(FailingLog(carts, lands = false)), servers.store)
        val _ = assertFailsWith<IllegalStateException> { repository.save(Cart.create(cartId, at)) }

        assertEquals(null, repository.findCart(cartId))
        repository.save(Cart.create(cartId, at)).unwrap()
        assertEquals(1, carts.events().size)
    }
}
