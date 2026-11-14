package io.dfox.commerce.infrastructure.sales.checkout

import kotlin.test.AfterTest
import io.dfox.commerce.infrastructure.TestServers
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutCursor
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.published.CheckoutId
import kotlinx.coroutines.runBlocking
import io.dfox.commerce.infrastructure.messaging.storeIn
import io.dfox.commerce.infrastructure.messaging.TopicSpecs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

class EventSourcedCheckoutRepositoryTest {

    private val servers = TestServers()

    @AfterTest
    fun closeServers() = servers.close()

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val checkouts = servers.log(TopicSpecs.checkouts)
    private val repository = EventSourcedCheckoutRepository(storeIn(checkouts), servers.store)

    /** A new checkout, started at [at], that expires at [expiresAt] */
    private suspend fun start(expiresAt: Instant): CheckoutId {
        val id = CheckoutId.random()
        repository.save(
            Checkout.create(
                id,
                cartId = CartId.random(),
                cartVersion = 1,
                reservationId = ReservationId.random(),
                lines = listOf(CheckoutLine(ProductId.random(), 1, Money.usd(1000).unwrap())),
                expiresAt = expiresAt,
                at = at
            )
        ).unwrap()
        return id
    }

    private suspend fun dueIds(at: Instant, after: CheckoutCursor? = null, size: Int = 10) =
        repository.findDue(at, after, size).items.map { it.id }

    @Test
    fun testDueCheckoutsComeSoonestFirstAndLeaveOutThoseNotYetDue() = runBlocking {
        val later = start(at + 2.minutes)
        val sooner = start(at + 1.minutes)
        val _ = start(at + 10.minutes)

        assertEquals(listOf(sooner, later), dueIds(at + 5.minutes))
    }

    @Test
    fun testEachBatchStartsAfterTheLastCheckoutOfTheOneBefore() = runBlocking {
        val ids = List(5) { minute -> start(at + (minute + 1).minutes) }

        val first = repository.findDue(at + 10.minutes, after = null, size = 2)
        val second = repository.findDue(at + 10.minutes, first.next, size = 2)
        val last = repository.findDue(at + 10.minutes, second.next, size = 2)

        assertEquals(ids.take(2), first.items.map { it.id })
        assertEquals(ids.drop(2).take(2), second.items.map { it.id })
        assertEquals(ids.drop(4), last.items.map { it.id })
        assertNull(last.next)
    }

    @Test
    fun testAnEndedCheckoutIsNoLongerDue() = runBlocking {
        val id = start(at + 1.minutes)
        val checkout = assertNotNull(repository.findById(id))

        repository.save(checkout.cancel(at).unwrap()).unwrap()

        assertEquals(emptyList(), dueIds(at + 5.minutes))
    }

    @Test
    fun testACheckoutWhosePaymentWasAbandonedIsDueAgain() = runBlocking {
        val id = start(at + 1.minutes)
        repository.save(assertNotNull(repository.findById(id)).beginCompletion(at).unwrap()).unwrap()
        assertEquals(emptyList(), dueIds(at + 5.minutes))

        val completing = assertNotNull(repository.findById(id)?.completing)
        repository.save(completing.abandon(at)).unwrap()

        assertEquals(listOf(id), dueIds(at + 5.minutes))
    }

    @Test
    fun testAnotherCopyOfTheRepositoryKnowsWhichCheckoutsAreDue() = runBlocking {
        val due = start(at + 1.minutes)
        val ended = start(at + 2.minutes)
        repository.save(assertNotNull(repository.findById(ended)).cancel(at).unwrap()).unwrap()

        val rebuilt = EventSourcedCheckoutRepository(storeIn(checkouts), servers.store)

        assertEquals(listOf(due), rebuilt.findDue(at + 5.minutes, after = null, size = 10).items.map { it.id })
    }
}
