package io.dfox.commerce

import io.micrometer.core.instrument.MeterRegistry
import io.micrometer.core.instrument.composite.CompositeMeterRegistry
import io.dfox.commerce.infrastructure.messaging.kafka.StreamsAggregates
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.sales.cart.CartRepository
import io.dfox.commerce.domain.inventory.ReservationRepository
import io.dfox.commerce.domain.inventory.RestockRepository
import io.dfox.commerce.service.inventory.Inventory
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
import io.dfox.commerce.domain.catalog.attribute.AttributeAlreadyExists
import io.dfox.commerce.domain.catalog.attribute.AttributeRepository
import io.dfox.commerce.domain.catalog.product.ProductRepository
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.photo.PhotoStore
import io.dfox.commerce.domain.catalog.product.ProductVersionConflict
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.now
import io.dfox.commerce.infrastructure.PeriodicJob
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
import com.github.michaelbull.result.get
import java.math.BigDecimal
import kotlin.time.Duration
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.seconds

/**
 * Every component, wired by hand. A repository saves each change through [aggregates], to its
 * topic, which is the record of truth, and the payment processor saves each call as the webhook
 * it sends. Subscriptions carry what's in one context's topic to the
 * contexts that react to it, services report to the operations topic, and the logger and the
 * event log in the UI read the topics. See [Topics].
 */
open class Dependencies(
    val topics: Topics,
    // Where the product search keeps products, which it can build again from their topic
    searchIndex: SearchIndex,
    // Where photos' files are kept, which only their products' events name
    val photoStore: PhotoStore,
    // What saves every aggregate, and answers the payment processor's calls, through Kafka Streams
    val aggregates: StreamsAggregates,
    // The sales the admin reads, which keeps itself up to date from sales' log
    val salesReport: ProductSalesReport,
    val cartRepository: CartRepository = aggregates.cartRepository,
    val productRepository: ProductRepository = aggregates.productRepository,
    val attributeRepository: AttributeRepository = aggregates.attributeRepository,
    val inventoryRepository: InventoryRepository = aggregates.inventoryRepository,
    val reservationRepository: ReservationRepository = aggregates.reservationRepository,
    val restockRepository: RestockRepository = aggregates.restockRepository,
    val checkoutRepository: CheckoutRepository = aggregates.checkoutRepository,
    val orderRepository: OrderRepository = aggregates.orderRepository,
    val refundRepository: RefundRepository = aggregates.refundRepository,
    val paymentProcessor: PaymentProcessor = aggregates.paymentProcessor,
    val deadLetterRepository: DeadLetterRepository = aggregates.deadLetterRepository,
    jobInterval: Duration = 5.seconds,
    // A cart only expires after 30 days, so an hour late makes no difference
    cartExpiryInterval: Duration = 1.hours,
    // What the shop starts with, which is only the small shop unless the caller asks for more
    private val seed: Seed = Fixtures.seed,
    // Where the periodic jobs' runs are timed, which records nothing unless main hands in a registry
    meters: MeterRegistry = CompositeMeterRegistry()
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
        deadLetters = deadLetterRecorder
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

    /** Who reacts to what. Each subscription is its own consumer group, so each keeps its own place. */
    val messaging = Messaging(
        subscriptions = listOf(
            subscription("inventory-from-sales", topics.sales, inventoryService::handle),
            subscription("payments-from-sales", topics.sales, refundService::handle),
            subscription("sales-from-inventory", topics.inventory, returnService::handle),
            subscription("sales-from-payments", topics.payments, returnService::handle),
            // The processor's webhooks, which finish a sale whose request stopped after paying
            subscription("sales-from-payment-webhooks", topics.paymentWebhooks, checkoutService::handle),
            productSearch.subscription
        ),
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
        photoStore,
        serviceLog = serviceLog("admin")
    )

    val photoService = PhotoService(photoStore, serviceLog("photo"))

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

    val eventLogger = EventLogger(topics.all)

    val cartExpiry = PeriodicJob("cart-expiry", cartExpiryInterval, serviceLog("jobs"), meters = meters) {
        onSweeper { val _ = cartService.expireCarts() }
    }

    val completionRecovery = PeriodicJob("completion-recovery", jobInterval, serviceLog("jobs"), meters = meters) {
        onSweeper { val _ = checkoutService.recoverCompletions() }
    }

    val reservationExpiry = PeriodicJob("reservation-expiry", jobInterval, serviceLog("jobs"), meters = meters) {
        onSweeper { val _ = checkoutService.expireReservations() }
    }

    /** Seeds the shop on a node that has taken over the sweeping since it started, as [seedShop] says */
    val seeding = PeriodicJob("seeding", jobInterval, serviceLog("jobs"), meters = meters) {
        seedShop()
    }

    // Whether this node has seeded since it last became the sweeper, which only seedShop changes,
    // as it starts and then in the seeding job, one after the other
    @Volatile
    private var seededAsSweeper = false

    /** Runs [sweep] if this node is the one that sweeps, as [Sweeper] explains */
    private suspend fun onSweeper(sweep: suspend () -> Unit) {
        if (topics.sweeper.sweepsHere()) {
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
        handle = handle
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

    /**
     * Seeds the shop, if this node is the one that sweeps and hasn't seeded since it became it, and
     * builds the search if it hasn't been. Each node calls it as it starts, and then the seeding
     * job does, so a node that takes over the sweeping finishes a seed that stopped part way, such
     * as when the node seeding a first start went. Everything is saved in its topic, so a later
     * seed finds the data already there: a product whose SKU or ID is taken was seeded before, and
     * is passed over, and a photo that's stored, or a product that has it, isn't stored or added
     * again. Its stock is received only if it has never had any, which the product's task
     * checks as it runs the command, so a seed can be repeated, even by two nodes at once, without
     * receiving it twice. The others read what's saved, from their own copy of every aggregate.
     *
     * A node that stops sweeping part way through stops seeding, and seeds again if it becomes the
     * sweeper again. The subscriptions start once the first call returns, since the search is
     * built before its subscription runs.
     */
    suspend fun seedShop() {
        val sweeper = topics.sweeper
        if (!sweeper.sweepsHere()) {
            seededAsSweeper = false
            return
        }
        if (seededAsSweeper) {
            return
        }
        // A product needs its attributes, so they're seeded first
        Fixtures.attributes.forEach { attribute -> seedAttribute(attribute) }
        seed.products.forEach { product ->
            if (!sweeper.sweepsHere()) {
                return
            }
            seedProduct(product)
        }
        seedSearch()
        seededAsSweeper = true
    }

    private suspend fun seedSearch() {
        // A new search index holds nothing, but its subscription carries on from where it got
        // to, so it's built from every product before it starts, by one node, which also takes
        // in what was seeded before the subscription ran
        productSearch.buildIfNew()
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
        if (seeded != null) {
            seedPhoto(seeded, product.photo)
            seed.stockBySku[product.sku]?.let { quantity ->
                inventory.receiveFirst(seeded, quantity, now()).unwrap()
            }
        }
    }

    /**
     * Stores [photo], unless an earlier seed did, and adds it to the product [id], unless it has it.
     * It's saved as the same event an admin's change would be. If another node seeding at the same
     * time added it first, the version conflict that this save meets is that node's, so it's left.
     */
    private suspend fun seedPhoto(id: ProductId, photo: FixturePhoto) {
        if (!photoStore.contains(photo.id)) {
            photoStore.save(photo.id, Photo.of(photo.bytes()).unwrap())
        }
        val product = productRepository.findById(id) ?: throw IllegalStateException("Product $id was seeded but isn't there")
        if (photo.id in product.photos) {
            return
        }
        val saved = productRepository.save(product.addPhoto(photo.id, now()).unwrap())
        if (saved.getError() !is ProductVersionConflict) {
            saved.unwrap()
        }
    }
}
