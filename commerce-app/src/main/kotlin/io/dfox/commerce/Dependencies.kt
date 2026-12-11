package io.dfox.commerce

import io.dfox.commerce.domain.sales.shopper.ShopperRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.shopper.StreamsShopperRepository
import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.attribute.StreamsAttributeRepository
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.family.StreamsProductFamilyRepository
import io.dfox.commerce.service.catalog.family.ProductFamilyService
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.showcase.StreamsShowcaseRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.cart.StreamsCartRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.checkout.StreamsCheckoutRepository
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsDeadLetterRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsInventoryRepository
import io.dfox.commerce.infrastructure.messaging.kafka.sales.order.StreamsOrderRepository
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsPaymentProcessor
import io.dfox.commerce.infrastructure.messaging.kafka.catalog.product.StreamsProductRepository
import io.dfox.commerce.infrastructure.messaging.kafka.payments.StreamsRefundRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsReservationRepository
import io.dfox.commerce.infrastructure.messaging.kafka.inventory.StreamsRestockRepository
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.service.inventory.Inventory
import io.dfox.commerce.domain.inventory.InventoryRepository
import io.dfox.commerce.domain.sales.checkout.CheckoutRepository
import io.dfox.commerce.domain.sales.order.OrderRepository
import io.dfox.commerce.domain.payments.PaymentProcessor
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.family.ProductFamilyRepository
import io.dfox.commerce.domain.catalog.showcase.ShowcaseRepository
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.showcase.ShowcaseService
import io.dfox.commerce.infrastructure.PeriodicJob
import io.dfox.commerce.service.reporting.ProductSalesReport
import io.dfox.commerce.infrastructure.catalog.search.IndexedProductSearch
import io.dfox.commerce.infrastructure.backoffice.IndexedRecords
import io.dfox.commerce.infrastructure.search.RecordIndex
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
import io.dfox.commerce.infrastructure.messaging.Messaging
import io.dfox.commerce.infrastructure.messaging.Subscription
import io.dfox.commerce.infrastructure.messaging.TopicDomainEventFeed
import io.dfox.commerce.infrastructure.messaging.TopicEntityEvents
import io.dfox.commerce.infrastructure.messaging.TopicServiceLog
import io.dfox.commerce.infrastructure.messaging.Topics
import io.dfox.commerce.service.ServiceError
import io.dfox.commerce.service.ServiceLog
import com.github.michaelbull.result.Result
import io.dfox.commerce.domain.operations.deadletter.DeadLetterRepository
import io.dfox.commerce.service.backoffice.DeadLetterService
import io.dfox.commerce.service.backoffice.EntityHistoryService
import io.dfox.commerce.service.backoffice.RecordService
import com.github.michaelbull.result.get
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * Every component, wired by hand. A repository saves each change through [aggregates], to its
 * topic, which is the record of truth, and the payment processor saves each call as the webhook
 * it sends. Subscriptions carry what's in one context's topic to the contexts that react to it,
 * services report to the operations topic, and the logger and the event log in the UI read the
 * topics. Each repository is a parameter, so a test can swap it.
 *
 * @property topics every topic
 * @param searchIndex where the product search keeps products, which it can build again from their
 * topic
 * @param recordIndex where every topic's records are kept, to be found by the work they were
 * written for, which can be built again from the topics
 * @property photoStore where photos' files are kept, which only their products' events name
 * @property aggregates what runs every aggregate, and the payment processor's calls, through Kafka
 * Streams, which each repository below is built on
 * @property salesReport the sales the admin reads, which keeps itself up to date from sales' log
 * @property cartRepository carts
 * @property shopperRepository shoppers, and the cart each is using
 * @property productRepository products
 * @property attributeRepository attributes
 * @property productFamilyRepository families of products
 * @property showcaseRepository showcases
 * @property inventoryRepository each product's stock
 * @property reservationRepository reservations of stock across products
 * @property restockRepository each restock that has finished
 * @property checkoutRepository checkouts
 * @property orderRepository orders
 * @property refundRepository what came of each refund
 * @property paymentProcessor the stand-in payment processor
 * @property deadLetterRepository records that subscriptions gave up on
 * @param jobInterval how often the reservation expiry and the completion recovery run
 * @param cartExpiryInterval how often the cart expiry runs. A cart only expires after 30 days, so an
 * hour late makes no difference.
 * @param searchBuildInterval how often the node that sweeps checks that the product search's index
 * has been built
 * @param meters where the periodic jobs' runs are timed, which records nothing unless main hands in
 * a registry
 */
class Dependencies(
    val topics: Topics,
    searchIndex: SearchIndex,
    recordIndex: RecordIndex,
    val photoStore: PhotoStore,
    val aggregates: StreamsAggregates,
    val salesReport: ProductSalesReport,
    val cartRepository: CartRepository = StreamsCartRepository(aggregates),
    val shopperRepository: ShopperRepository = StreamsShopperRepository(aggregates),
    val productRepository: ProductRepository = StreamsProductRepository(aggregates),
    val attributeRepository: AttributeRepository = StreamsAttributeRepository(aggregates),
    val productFamilyRepository: ProductFamilyRepository = StreamsProductFamilyRepository(aggregates),
    val showcaseRepository: ShowcaseRepository = StreamsShowcaseRepository(aggregates),
    val inventoryRepository: InventoryRepository = StreamsInventoryRepository(aggregates),
    val reservationRepository: ReservationRepository = StreamsReservationRepository(aggregates),
    val restockRepository: RestockRepository = StreamsRestockRepository(aggregates),
    val checkoutRepository: CheckoutRepository = StreamsCheckoutRepository(aggregates),
    val orderRepository: OrderRepository = StreamsOrderRepository(aggregates),
    val refundRepository: RefundRepository = StreamsRefundRepository(aggregates),
    val paymentProcessor: PaymentProcessor = StreamsPaymentProcessor(aggregates),
    val deadLetterRepository: DeadLetterRepository = StreamsDeadLetterRepository(aggregates),
    jobInterval: Duration = 5.seconds,
    cartExpiryInterval: Duration = 1.hours,
    searchBuildInterval: Duration = 1.minutes,
    meters: MeterRegistry = CompositeMeterRegistry()
) {
    /** Inventory's steps across products, which the services share */
    val inventory = Inventory(inventoryRepository, reservationRepository, restockRepository)

    // The dead letter service replays through the subscriptions, which record what they give up
    // on through the service, so they're given this, which only finds the service once one does
    private val deadLetterRecorder = DeadLetterRecorder { deadLettered -> recordDeadLetter(deadLettered) }

    /** The product search, kept up to date from the products and families topics */
    val productSearch = IndexedProductSearch(
        products = topics.products,
        families = topics.productFamilies,
        productRepository,
        familyRepository = productFamilyRepository,
        index = searchIndex,
        serviceLog = serviceLog("product-search"),
        deadLetters = deadLetterRecorder
    )

    /** What shoppers do with their carts, and the carts' expiry */
    val cartService = CartService(
        cartRepository,
        shopperRepository,
        productRepository,
        productFamilyRepository,
        attributeRepository,
        productSearch,
        inventory,
        checkoutRepository,
        serviceLog = serviceLog("cart")
    )

    /** Checking carts out and paying for them, and the sweeps that finish or end checkouts */
    val checkoutService = CheckoutService(
        cartRepository,
        shopperRepository,
        productRepository,
        inventory,
        checkoutRepository,
        orderRepository,
        paymentProcessor,
        serviceLog = serviceLog("checkout")
    )

    /** Orders' returns, and what sales does with inventory's and payments' events about them */
    val returnService = ReturnService(orderRepository, serviceLog("return"))

    /**
     * What inventory does with sales' events: a return's items come back into stock, and a paid
     * checkout's stock is sold.
     */
    val inventoryService = InventoryService(inventory, serviceLog("inventory"))

    /** What payments does with sales' events, which is refund a return */
    val refundService = RefundService(paymentProcessor, refundRepository, serviceLog("refund"))

    /** Who reacts to what. Each subscription is its own consumer group, so each keeps its own place. */
    val messaging = Messaging(
        subscriptions = listOf(
            subscription("inventory-from-sales", topics.sales, inventoryService::handle),
            subscription("payments-from-sales", topics.sales, refundService::handle),
            subscription("sales-from-inventory", topics.inventory, returnService::handle),
            subscription("sales-from-payments", topics.payments, returnService::handle),
            // The processor's webhooks, which finish a sale whose request stopped after paying
            subscription("sales-from-payment-webhooks", topics.paymentWebhooks, checkoutService::handle),
            productSearch.subscription,
            productSearch.familySubscription
        ),
        deadLetters = deadLetterRepository
    )

    /** Records that subscriptions gave up on, which the admin replays or dismisses */
    val deadLetterService = DeadLetterService(deadLetterRepository, replayer = messaging, serviceLog("dead-letters"))

    /** The admin's catalog, stock and reports */
    val adminService = AdminService(
        productRepository,
        productFamilyRepository,
        attributeRepository,
        productSearch,
        inventory,
        orderRepository,
        salesReport,
        messaging,
        photoStore,
        serviceLog = serviceLog("admin")
    )

    /** Uploading and serving photos' files */
    val photoService = PhotoService(photoStore, serviceLog("photo"))

    /** Families of products */
    val productFamilyService = ProductFamilyService(
        familyRepository = productFamilyRepository,
        productRepository = productRepository,
        attributeRepository = attributeRepository,
        serviceLog = serviceLog("product-family")
    )

    /** Showcases, such as the home page's */
    val showcaseService = ShowcaseService(
        showcaseRepository = showcaseRepository,
        productRepository = productRepository,
        inventory = inventory,
        serviceLog = serviceLog("showcase")
    )

    /** Any entity's log, and the entity at each version in it, for the admin page */
    val entityHistoryService = EntityHistoryService(
        TopicEntityEvents(
            products = topics.products,
            attributes = topics.attributes,
            productFamilies = topics.productFamilies,
            showcases = topics.showcases,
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

    /** Logs every topic */
    val eventLogger = EventLogger(topics.all)

    /** Every topic's records, kept in an index to be found by the work they were written for */
    val records = IndexedRecords(
        logs = topics.all,
        index = recordIndex,
        serviceLog = serviceLog("records"),
        sweeper = topics.sweeper
    )

    /** What a piece of work led to, and what was done for someone, for the back office */
    val recordService = RecordService(records)

    /** Expires carts no one has changed for long enough, on the node that sweeps */
    val cartExpiry = PeriodicJob(
        name = "cart-expiry",
        interval = cartExpiryInterval,
        serviceLog = serviceLog("jobs"),
        meters = meters
    ) {
        onSweeper { val _ = cartService.expireCarts() }
    }

    /** Settles checkouts left completing by a request that stopped part way, on the node that sweeps */
    val completionRecovery = PeriodicJob(
        name = "completion-recovery",
        interval = jobInterval,
        serviceLog = serviceLog("jobs"),
        meters = meters
    ) {
        onSweeper { val _ = checkoutService.recoverCompletions() }
    }

    /** Records the checkouts that have expired, and releases expired stock, on the node that sweeps */
    val reservationExpiry = PeriodicJob(
        name = "reservation-expiry",
        interval = jobInterval,
        serviceLog = serviceLog("jobs"),
        meters = meters
    ) {
        onSweeper { val _ = checkoutService.expireReservations() }
    }

    /**
     * Builds the product search again if its index is new, as after OpenSearch lost it while the
     * nodes ran, on the node that sweeps. Seeding builds it when a node starts.
     */
    val searchBuild = PeriodicJob(
        name = "product-search-build",
        interval = searchBuildInterval,
        serviceLog = serviceLog("jobs"),
        meters = meters
    ) {
        onSweeper { productSearch.buildIfNew() }
    }

    /**
     * Runs [sweep] if this node is the one that sweeps, as
     * [Sweeper][io.dfox.commerce.infrastructure.messaging.Sweeper] explains.
     */
    private suspend fun onSweeper(sweep: suspend () -> Unit) {
        if (topics.sweeper.sweepsHere()) {
            sweep()
        }
    }

    /** Where [source], such as a service, reports to, keyed by its name */
    private fun serviceLog(source: String): ServiceLog = TopicServiceLog(source, topics.operations)

    /**
     * A subscription to [log] named [name], which hands each event to [handle], reports to its own
     * service log and records what it gives up on as a dead letter
     */
    private fun <E : Any> subscription(
        name: String,
        log: EventLog<E>,
        handle: suspend (E) -> Result<Unit, ServiceError>
    ) = Subscription(
        name,
        log,
        serviceLog = serviceLog(name),
        deadLetters = deadLetterRecorder,
        handle = handle
    )

    /** Records what a subscription gave up on, through the dead letter service */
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
}
