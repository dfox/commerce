package io.dfox.commerce.infrastructure.messaging.kafka

import io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper.StreamsShopperRepository
import io.dfox.commerce.domain.sales.shopper.Shopper
import io.dfox.commerce.domain.sales.shopper.ShopperId
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.ProductPhotoAdded
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.domain.catalog.showcase.ShowcaseProductAdded
import io.dfox.commerce.domain.inventory.ReservationHeld
import io.dfox.commerce.domain.inventory.StockChange
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.inventory.published.RestockId
import io.dfox.commerce.domain.inventory.published.StockRestocked
import io.dfox.commerce.domain.operations.deadletter.DeadLetterId
import io.dfox.commerce.domain.operations.deadletter.DeadLetterReplayed
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.published.RefundRejected
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.checkout.CheckoutCompletionBegan
import io.dfox.commerce.domain.sales.order.ReturnRefundFailed
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.domain.sales.published.OrderId
import io.dfox.commerce.domain.sales.published.ReturnId
import io.dfox.commerce.infrastructure.avro.ProcessorAnswer
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsReservationRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsRestockRepository
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute.StreamsAttributeRepository
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.family.StreamsProductFamilyRepository
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.StreamsProductRepository
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.showcase.StreamsShowcaseRepository
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsPaymentProcessor
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsRefundRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.cart.StreamsCartRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout.StreamsCheckoutRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.order.StreamsOrderRepository
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.time.Instant

/**
 * What each repository does with a reply its aggregate never gets, which only a bug could cause,
 * so the broker can't be made to give it. The aggregates are mocked to give each one, since
 * [StreamsAggregates] is a class rather than a port.
 */
class StreamsRepositoryRepliesTest {

    private val at = Instant.parse("2026-01-01T12:00:00Z")
    private val aggregates = mockk<StreamsAggregates>()

    // Every reply a save that proposes an event can't get, since it claims no unique key and refuses nothing of its own
    private val neverToAProposal = listOf(
        CommandReply.Duplicate("key"),
        CommandReply.Refused("Out of sequence"),
        CommandReply.Rejected(CartNotFound(CartId.random())),
        CommandReply.Handled(1),
        CommandReply.Answered(ProcessorAnswer.Done)
    )

    // Every reply a save that's only ever created can't get, which is every other one but already existing
    private val neverToACreation = neverToAProposal + listOf(CommandReply.NotFound, CommandReply.Conflict(1))

    /** Each of [replies] to a proposal makes [save] throw */
    private fun assertBugs(replies: List<CommandReply>, save: suspend () -> Any) = runBlocking {
        for (reply in replies) {
            coEvery { aggregates.propose<Any, Any>(any(), any()) } returns reply

            val _ = assertFailsWith<IllegalStateException>(reply.toString()) { save() }
        }
    }

    @Test
    fun `a cart, shopper, checkout, order, attribute, family or dead letter given a reply its saves never get is a bug`() {
        assertBugs(neverToAProposal) { StreamsCartRepository(aggregates).save(Cart.create(CartId.random(), ShopperId.random(), at)) }
        assertBugs(neverToAProposal) { StreamsShopperRepository(aggregates).save(Shopper.create(ShopperId.random(), CartId.random(), at, signedIn = false)) }
        assertBugs(neverToAProposal) { StreamsCheckoutRepository(aggregates).save(CheckoutCompletionBegan(CheckoutId.random(), 1, at)) }
        assertBugs(neverToAProposal) { StreamsOrderRepository(aggregates).save(ReturnRefundFailed(OrderId.random(), 1, at, ReturnId.random())) }
        assertBugs(neverToAProposal) {
            StreamsAttributeRepository(aggregates).save(Attribute.create(AttributeId.random(), mapOf("en" to "Color"), at).unwrap())
        }
        assertBugs(neverToAProposal) {
            StreamsProductFamilyRepository(aggregates).save(
                ProductFamily.create(ProductFamilyId.random(), mapOf("en" to ProductTextInput("Lead", "A lead")), listOf(AttributeId.random()), at).unwrap()
            )
        }
        assertBugs(neverToAProposal) { StreamsDeadLetterRepository(aggregates).save(DeadLetterReplayed(DeadLetterId.random(), 1, at)) }
    }

    @Test
    fun `a product or showcase whose change takes a key only a new one claims is a bug`() {
        // A new one's taken key is a duplicate SKU or name, which the repository refuses rather than throws for
        val toCreation = neverToAProposal.filterNot { it is CommandReply.Duplicate }
        val created = Product.create(ProductId.random(), "LAMP-1", mapOf("en" to ProductTextInput("Lamp", "A lamp")), emptyMap(), cents(1000), at).unwrap()

        assertBugs(toCreation) { StreamsProductRepository(aggregates).save(created) }
        assertBugs(neverToAProposal) { StreamsProductRepository(aggregates).save(ProductPhotoAdded(ProductId.random(), 1, at, PhotoId.random())) }
        assertBugs(toCreation) {
            StreamsShowcaseRepository(aggregates).save(Showcase.create(ShowcaseId.random(), ShowcaseName.HOME, emptyList(), at).unwrap())
        }
        assertBugs(neverToAProposal) { StreamsShowcaseRepository(aggregates).save(ShowcaseProductAdded(ShowcaseId.random(), 1, at, ProductId.random())) }
    }

    @Test
    fun `a reservation refused with another context's error or given a reply its saves never get is a bug`() {
        assertBugs(neverToAProposal) { StreamsReservationRepository(aggregates).save(ReservationHeld(ReservationId.random(), 1, at)) }
    }

    @Test
    fun `a restock or a refund's outcome, which are only ever created, given any other reply is a bug`() {
        assertBugs(neverToACreation) { StreamsRestockRepository(aggregates).save(StockRestocked(RestockId.random())) }
        assertBugs(neverToACreation) { StreamsRefundRepository(aggregates).save(RefundRejected("return-1")) }
    }

    @Test
    fun `a stock change refused with another context's error or given a reply its commands never get is a bug`() = runBlocking {
        val replies = listOf(
            CommandReply.Rejected(CartNotFound(CartId.random())),
            CommandReply.Refused("Out of sequence"),
            CommandReply.Accepted,
            CommandReply.AlreadyExists,
            CommandReply.Removed,
            CommandReply.NotFound,
            CommandReply.Conflict(1),
            CommandReply.Duplicate("key"),
            CommandReply.Answered(ProcessorAnswer.Done)
        )
        for (reply in replies) {
            coEvery { aggregates.handle<Any, Any>(any(), any()) } returns reply

            val _ = assertFailsWith<IllegalStateException>(reply.toString()) {
                StreamsInventoryRepository(aggregates).change(ProductId.random(), StockChange.Receive(1, at))
            }
        }
    }

    @Test
    fun `a call to the processor answered for another kind of call is a bug`() = runBlocking {
        val processor = StreamsPaymentProcessor(aggregates)
        coEvery { aggregates.call(any()) } returns ProcessorAnswer.Done

        val _ = assertFailsWith<IllegalStateException> { processor.authorize(Money.usd(1000).unwrap(), PaymentMethod("pm_card_visa"), "ref", "key") }
        val _ = assertFailsWith<IllegalStateException> { processor.capture("auth-1", "key") }
        val _ = assertFailsWith<IllegalStateException> { processor.refund("capture-1", Money.usd(1000).unwrap(), "ref", "key") }
        coEvery { aggregates.call(any()) } returns ProcessorAnswer.Captured(mockk())
        val _ = assertFailsWith<IllegalStateException> { processor.void("auth-1", "key") }
    }
}
