package io.dfox.commerce

import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.infrastructure.sales.cart.EventSourcedCartRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedInventoryRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedReservationRepository
import io.dfox.commerce.infrastructure.inventory.EventSourcedRestockRepository
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.infrastructure.catalog.attribute.EventSourcedAttributeRepository
import io.dfox.commerce.infrastructure.catalog.product.EventSourcedProductRepository
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.catalog.product.DuplicateSku
import io.dfox.commerce.domain.catalog.product.ProductAlreadyExists
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.published.Sku
import com.github.michaelbull.result.getError
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.infrastructure.messaging.StreamMoved
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.service.now
import io.dfox.commerce.infrastructure.payments.FakePaymentProcessor
import io.dfox.commerce.infrastructure.sales.checkout.EventSourcedCheckoutRepository
import io.dfox.commerce.infrastructure.sales.order.EventSourcedOrderRepository
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.infrastructure.reporting.StoredProductSalesReport
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.search.SearchIndex
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.order.ReturnService
import io.dfox.commerce.service.inventory.InventoryService
import io.dfox.commerce.service.payments.RefundService
import io.dfox.commerce.domain.payments.RefundRepository
import io.dfox.commerce.infrastructure.messaging.DeadLetterRecorder
import io.dfox.commerce.infrastructure.messaging.EventDeadLettered
import io.dfox.commerce.infrastructure.messaging.EventLog
import io.dfox.commerce.infrastructure.messaging.EventSourcedRepository
import io.dfox.commerce.infrastructure.messaging.IntegrationEventTranslator
import io.dfox.commerce.domain.sales.checkout.CheckoutEvent
import io.dfox.commerce.domain.sales.order.OrderEvent
import io.dfox.commerce.domain.sales.published.SalesIntegrationEvent
import io.dfox.commerce.infrastructure.messaging.owns
import io.dfox.commerce.infrastructure.cluster.NodeRequests
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.TopicDomainEventFeed
import io.dfox.commerce.infrastructure.messaging.TopicEntityEvents
import io.dfox.commerce.infrastructure.messaging.TopicServiceLog
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceLog
import com.github.michaelbull.result.Result
import io.dfox.commerce.infrastructure.payments.EventSourcedRefundRepository
import io.dfox.commerce.infrastructure.operations.deadletter.EventSourcedDeadLetterRepository
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.service.backoffice.DeadLetterService
import io.dfox.commerce.service.backoffice.EntityHistoryService
import com.github.michaelbull.result.get
import io.dfox.commerce.infrastructure.store.Store
import java.math.BigDecimal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * Every component, wired by hand. A repository saves each change to its topic, which is the record
 * of truth, and the payment processor saves each call as the webhook it sends. Subscriptions carry what's in one context's topic to the
 * contexts that react to it, services report to the operations topic, and the logger and the
 * event log in the UI read the topics. See [Topics].
 */
open class Dependencies(
    val topics: Topics,
    // Where the repositories keep their copy of the topics. Each kind of value has a name of its own.
    val store: Store,
    // Where the product search keeps products, which it can build again from their topic
    searchIndex: SearchIndex,
    val cartRepository: CartRepository = EventSourcedCartRepository(topics.aggregateLogOf(topics.carts), store),
    val productRepository: ProductRepository =
        EventSourcedProductRepository(topics.aggregateLogOf(topics.products), store),
    val attributeRepository: AttributeRepository =
        EventSourcedAttributeRepository(topics.aggregateLogOf(topics.attributes), store),
    val inventoryRepository: InventoryRepository =
        EventSourcedInventoryRepository(topics.aggregateLogOf(topics.stock), store),
    val reservationRepository: ReservationRepository =
        EventSourcedReservationRepository(topics.aggregateLogOf(topics.reservations), store),
    val restockRepository: RestockRepository =
        EventSourcedRestockRepository(topics.aggregateLogOf(topics.inventory), store),
    val checkoutRepository: CheckoutRepository =
        EventSourcedCheckoutRepository(topics.aggregateLogOf(topics.checkouts), store),
    val orderRepository: OrderRepository =
        EventSourcedOrderRepository(topics.aggregateLogOf(topics.orders), store),
    val refundRepository: RefundRepository =
        EventSourcedRefundRepository(topics.aggregateLogOf(topics.payments), store),
    val paymentProcessor: PaymentProcessor =
        FakePaymentProcessor(topics.aggregateLogOf(topics.paymentWebhooks), store),
    val deadLetterRepository: DeadLetterRepository =
        EventSourcedDeadLetterRepository(topics.aggregateLogOf(topics.deadLetters), store),
    jobInterval: Duration = 5.seconds,
    // A cart only expires after 30 days, so an hour late makes no difference
    cartExpiryInterval: Duration = 1.hours,
    // What the shop starts with, which is only the small shop unless the caller asks for more
    private val seed: Seed = Fixtures.seed,
    // Another sales report to read in place of the stored one, such as the one on Kafka Streams, which keeps itself up
    private val otherSalesReport: ProductSalesReport? = null,
    // Whether translators publish what sales tells the other contexts, which checkouts and orders
    // saved through Kafka Streams publish themselves, as they're saved
    translatesSales: Boolean = true
) {
    /** Inventory's steps across products, which the services share */
    val inventory = Inventory(inventoryRepository, reservationRepository, restockRepository)

    // The dead letter service replays through the subscriptions, which record what they give up
    // on through the service, so they're given this, which only finds the service once one does
    private val deadLetterRecorder = DeadLetterRecorder { deadLettered -> recordDeadLetter(deadLettered) }

    val productSearch = IndexedProductSearch(
        products = topics.products,
        productRepository,
        index = searchIndex,
        serviceLog = serviceLog("product-search"),
        deadLetters = deadLetterRecorder,
        ownership = topics.ownership
    )

    val cartService = CartService(
        cartRepository,
        productRepository,
        attributeRepository,
        productSearch,
        inventory,
        checkoutRepository,
        serviceLog = serviceLog("cart")
    )

    val checkoutService = CheckoutService(
        cartRepository,
        productRepository,
        inventory,
        checkoutRepository,
        orderRepository,
        paymentProcessor,
        serviceLog = serviceLog("checkout")
    )

    val returnService = ReturnService(orderRepository, serviceLog("return"))

    val inventoryService = InventoryService(inventory, serviceLog("inventory"))

    val refundService = RefundService(paymentProcessor, refundRepository, serviceLog("refund"))

    val productSales = StoredProductSalesReport(
        salesLog = topics.sales,
        serviceLog = serviceLog("product-sales"),
        store,
        deadLetters = deadLetterRecorder,
        ownership = topics.ownership,
        nodes = topics.nodes,
        counter = SWEEPER
    )

    /** The sales the admin reads: the stored report, unless another was given, which then counts them instead */
    val salesReport: ProductSalesReport = otherSalesReport ?: productSales

    /** What sales tells the other contexts, published from the checkouts and orders topics once they're saved */
    private val salesTranslators = if (translatesSales) {
        listOf(
            translator("sales-from-checkouts", topics.checkouts, CheckoutEvent.Companion::integrationEventFor),
            translator("sales-from-orders", topics.orders, OrderEvent.Companion::integrationEventFor)
        )
    }
    else {
        emptyList()
    }

    /** Who reacts to what. Each subscription is its own consumer group, so each keeps its own place. */
    val messaging = Messaging(
        subscriptions = salesTranslators.map { it.subscription } + listOf(
            subscription("inventory-from-sales", topics.sales, inventoryService::handle),
            subscription("payments-from-sales", topics.sales, refundService::handle),
            subscription("sales-from-inventory", topics.inventory, returnService::handle),
            subscription("sales-from-payments", topics.payments, returnService::handle),
            // The processor's webhooks, which finish a sale whose request stopped after paying
            subscription("sales-from-payment-webhooks", topics.paymentWebhooks, checkoutService::handle),
            productSearch.subscription
        ) + listOfNotNull(productSales.subscription.takeIf { otherSalesReport == null }),
        deadLetters = deadLetterRepository
    )

    val deadLetterService = DeadLetterService(deadLetterRepository, replayer = messaging, serviceLog("dead-letters"))

    val adminService = AdminService(
        productRepository,
        attributeRepository,
        productSearch,
        inventory,
        orderRepository,
        salesReport,
        messaging,
        serviceLog = serviceLog("admin")
    )

    /** Any entity's log, and the entity at each version in it, for the admin page */
    val entityHistoryService = EntityHistoryService(
        TopicEntityEvents(
            products = topics.products,
            attributes = topics.attributes,
            carts = topics.carts,
            checkouts = topics.checkouts,
            orders = topics.orders,
            reservations = topics.reservations,
            serviceLog = serviceLog("entity-history")
        ),
        serviceLog("entity-history")
    )

    /** The domain's events as they happen, for the event log in the UI */
    val eventFeed = TopicDomainEventFeed(
        carts = topics.carts,
        checkouts = topics.checkouts,
        orders = topics.orders,
        products = topics.products,
        stock = topics.stock,
        payments = topics.paymentWebhooks,
        serviceLog = serviceLog("events")
    )

    val eventLogger = EventLogger(topics.all, topics.ownership)

    /** What this node answers other nodes about the entities it owns, and the sales it counts */
    val nodeRequests = NodeRequests(
        listOf(
            cartRepository,
            productRepository,
            attributeRepository,
            inventoryRepository,
            reservationRepository,
            restockRepository,
            checkoutRepository,
            orderRepository,
            refundRepository,
            paymentProcessor,
            deadLetterRepository
        ).mapNotNull { repository -> (repository as? EventSourcedRepository<*, *>)?.requests } +
            listOfNotNull(productSales.requests.takeIf { otherSalesReport == null })
    )

    val cartSnapshotUpdates = PeriodicJob("cart-snapshots", jobInterval, serviceLog("jobs")) {
        onSweeper { val _ = cartService.updateSnapshots() }
    }

    val cartExpiry = PeriodicJob("cart-expiry", cartExpiryInterval, serviceLog("jobs")) {
        onSweeper { val _ = cartService.expireCarts() }
    }

    val completionRecovery = PeriodicJob("completion-recovery", jobInterval, serviceLog("jobs")) {
        onSweeper { val _ = checkoutService.recoverCompletions() }
    }

    val reservationExpiry = PeriodicJob("reservation-expiry", jobInterval, serviceLog("jobs")) {
        onSweeper { val _ = checkoutService.expireReservations() }
    }

    /**
     * Runs [sweep] if this node is the one that sweeps, which is whichever owns [SWEEPER]. A sweep
     * reads indexes that span every stream, and sends its saves to their owners, so one node
     * sweeping is enough, and a sweep that two nodes ran at once would only do its work twice. If
     * that node goes, the next owner of the stream sweeps.
     */
    private suspend fun onSweeper(sweep: suspend () -> Unit) {
        if (topics.ownership.owns(SWEEPER)) {
            sweep()
        }
    }

    /** Where [source], such as a service, reports to, keyed by its name */
    private fun serviceLog(source: String): ServiceLog = TopicServiceLog(source, topics.operations)

    private fun <E : Any> subscription(
        name: String,
        log: EventLog<E>,
        handle: suspend (E) -> Result<Unit, ServiceError>
    ) = Subscription(
        name,
        log,
        serviceLog = serviceLog(name),
        deadLetters = deadLetterRecorder,
        ownership = topics.ownership,
        handle = handle
    )

    private fun <E : Any> translator(
        name: String,
        log: EventLog<E>,
        translate: (E) -> SalesIntegrationEvent?
    ) = IntegrationEventTranslator(
        name,
        source = log,
        target = topics.aggregateLogOf(topics.sales),
        serviceLog = serviceLog(name),
        deadLetters = deadLetterRecorder,
        ownership = topics.ownership,
        translate = translate
    )

    private suspend fun recordDeadLetter(deadLettered: EventDeadLettered) {
        val record = deadLettered.record
        val _ = deadLetterService.record(
            subscription = deadLettered.group,
            source = record.log,
            position = record.position.encoded(),
            key = record.key,
            eventType = record.event.get()?.let { it::class.simpleName },
            reason = deadLettered.lastError,
            attempts = deadLettered.attempts
        )
    }

    /** Whether this node owns [key] in [log], so that it alone seeds it */
    private fun owns(log: EventLog<*>, key: Any): Boolean = topics.ownership.owns(log.streamOfKey(key.toString()))

    /**
     * Seeds the shop the first time it starts, and builds the sales and the search if they're new.
     * Everything else is saved in its topic and rebuilt from it, so a later start finds the seed
     * data already there:
     * a product whose SKU or ID is taken was seeded before, and is passed over. Its stock is
     * received only if it has never had any, which also finishes a seed that stopped between
     * saving a product and receiving its stock. Each node seeds only what it owns, so that
     * nodes starting together don't wait for each other. A product is seeded by the owner of its
     * SKU, since the catalog keeps it there, and its stock has the same key as the product.
     *
     * It still sends saves to other nodes, as every node tries every attribute, and one that
     * another node owns is saved there, so a node only seeds once it answers the others. Nodes that started together and
     * seeded as they were made would each wait for the others to answer, and none would. The
     * subscriptions start once it's done, since the sales and the search are built before theirs run.
     *
     * Nodes starting together share the partitions out more than once while they join, so a
     * stream can move away from a node in the middle of a save. Each step is tried again then, as
     * [retryingIfMoved] explains. A stream can also move while a node goes through the products,
     * from one that hasn't reached its products yet to one that has passed them, so a node goes
     * through them again until its streams stay the same for a whole pass.
     */
    suspend fun seedShop() {
        // Every node tries every attribute, since there are only a few, and a product needs its
        // attributes wherever it's seeded. A later try, or a later start, finds it there already.
        Fixtures.attributes.forEach { attribute ->
            retryingIfMoved { seedAttribute(attribute) }
        }

        // Each product is seeded by the owner of its SKU, where the catalog keeps it
        repeat(SEED_PASSES) {
            val before = topics.ownership.owned()
            seed.products.forEach { product ->
                if (owns(topics.products, product.sku)) {
                    retryingIfMoved { seedProduct(product) }
                }
            }
            if (topics.ownership.owned() == before) {
                return seedSearchAndSales()
            }
        }
        throw IllegalStateException("The streams kept moving while the products were seeded, so the nodes aren't settling")
    }

    private suspend fun seedSearchAndSales() {
        // A new store has no sales, but their subscription carries on from where it got to,
        // so they're built from every sale before it starts, by one node. The same goes for a
        // new search index, which also holds what was seeded before its subscription ran.
        onSweeper {
            if (otherSalesReport == null) {
                productSales.buildIfNew()
            }
            productSearch.buildIfNew()
        }
    }

    private suspend fun seedAttribute(attribute: FixtureAttribute) {
        val created = Attribute.create(attribute.id, attribute.names, now()).unwrap()
        val saved = attributeRepository.save(created)
        if (saved.getError() !is AttributeAlreadyExists) {
            saved.unwrap()
        }
    }

    private suspend fun seedProduct(product: FixtureProduct) {
        val sku = Sku.of(product.sku).unwrap()
        val id = productRepository.newId(sku)
        val created = Product.create(
            id = id,
            sku = product.sku,
            texts = product.texts,
            attributes = product.attributeValues,
            price = BigDecimal.valueOf(product.priceMinorUnits, 2),
            createdAt = now()
        ).unwrap()
        val saved = productRepository.save(created)
        val seeded = when (saved.getError()) {
            // Seeded by an earlier start
            is DuplicateSku -> productRepository.findBySku(sku)?.id
            is ProductAlreadyExists -> id
            else -> {
                saved.unwrap()
                id
            }
        }
        if (seeded != null && inventory.findItem(seeded) == null) {
            seed.stockBySku[product.sku]?.let { quantity ->
                inventory.receive(seeded, quantity, now()).unwrap()
            }
        }
    }

    /**
     * Runs [step], and runs it again if a stream it saved to moved to another node before the save
     * was projected. Every step of the seed finds what an earlier try saved, as a later start
     * would, so trying again is safe, and the second try is sent to the stream's new owner. A
     * stream that keeps moving fails the seed, since the nodes aren't settling.
     */
    private suspend fun retryingIfMoved(step: suspend () -> Unit) {
        repeat(SEED_ATTEMPTS - 1) {
            try {
                return step()
            } catch (_: StreamMoved) {
                // Tried again below, by then with the stream's new owner
            }
        }
        step()
    }

    private companion object {
        // Enough to ride out the few rebalances of nodes starting together
        const val SEED_ATTEMPTS = 5
        const val SEED_PASSES = 5

        /** The stream whose owner runs the sweeps, which every node agrees on, since every log has it */
        const val SWEEPER = "p0"
    }
}
