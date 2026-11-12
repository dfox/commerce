package io.dfox.commerce.infrastructure.messaging

import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleted
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.CheckoutPaid
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.service.RecordingServiceLog
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Duration
import kotlin.time.Instant

class IntegrationEventTranslatorTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")

    // An event whose translation failed can be tried again straight away
    private val checkouts = InMemoryEventLog(TopicSpecs.checkouts, retryDelay = Duration.ZERO)
    private val sales = InMemoryEventLog(TopicSpecs.sales)

    private fun translator(target: EventLog<SalesIntegrationEvent> = sales) =
        IntegrationEventTranslator(
            "sales-from-checkouts",
            source = checkouts,
            target = storeIn(target),
            serviceLog = RecordingServiceLog(),
            translate = CheckoutEvent.Companion::integrationEventFor
        ).subscription

    /** A checkout that began paying and was paid for, with its stock held under [reservationId] */
    private suspend fun paidFor(id: CheckoutId, reservationId: ReservationId) {
        checkouts.publish(CheckoutCompletionBegan(id, sequenceNumber = 1, createdAt = at))
        checkouts.publish(CheckoutCompleted(id, sequenceNumber = 2, createdAt = at, reservationId))
    }

    @Test
    fun testPublishesWhatEachEventTellsOtherContextsAndNothingForTheRest() = runBlocking {
        val id = CheckoutId.random()
        val reservationId = ReservationId.random()
        paidFor(id, reservationId)

        val _ = translator().runOnce()

        assertEquals(listOf<SalesIntegrationEvent>(CheckoutPaid(id, reservationId)), sales.events())
    }

    @Test
    fun testAGroupThatAcknowledgedAnEventDoesntPublishItAgain() = runBlocking {
        paidFor(CheckoutId.random(), ReservationId.random())
        val _ = translator().runOnce()

        // As after a restart, since the group remembers where it got to
        val _ = translator().runOnce()

        assertEquals(1, sales.events().size)
    }

    @Test
    fun testAnIntegrationEventWhoseConfirmationIsLostIsPublishedAgain() = runBlocking {
        val id = CheckoutId.random()
        val reservationId = ReservationId.random()
        paidFor(id, reservationId)
        val translator = translator(FailingLog(sales, lands = true))

        while (translator.runOnce().failed) {
            continue
        }

        // Readers allow for the second copy, which comes straight after the first
        assertEquals(List(2) { CheckoutPaid(id, reservationId) }, sales.events())
    }
}
