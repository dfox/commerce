package io.dfox.commerce.http

import io.dfox.commerce.service.DomainEventFeed
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.backoffice.DeadLetterService
import io.dfox.commerce.service.backoffice.EntityHistoryService
import io.dfox.commerce.service.backoffice.RecordService
import io.dfox.commerce.service.catalog.family.ProductFamilyService
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.showcase.ShowcaseService
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.order.ReturnService
import io.dfox.commerce.service.now
import io.ktor.client.HttpClient
import io.ktor.client.HttpClientConfig
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.request.header
import io.ktor.http.HttpHeaders
import io.ktor.server.testing.ApplicationTestBuilder
import io.mockk.mockk
import kotlin.time.Instant

/** A mock of every service the routes call, for a test to say what each one answers */
class MockedServices {
    val cartService = mockk<CartService>()
    val checkoutService = mockk<CheckoutService>()
    val adminService = mockk<AdminService>()
    val returnService = mockk<ReturnService>()
    val deadLetterService = mockk<DeadLetterService>()
    val entityHistoryService = mockk<EntityHistoryService>()
    val recordService = mockk<RecordService>()
    val photoService = mockk<PhotoService>()
    val productFamilyService = mockk<ProductFamilyService>()
    val showcaseService = mockk<ShowcaseService>()
    val eventFeed = mockk<DomainEventFeed>()
}

/**
 * The routes, and the JSON they're read and written as, calling [services], or [photoService] in
 * place of its mock where a test needs a real one, with sessions judged by [clock] and admins signed
 * in to [keycloak]
 */
fun ApplicationTestBuilder.routesOn(
    services: MockedServices,
    photoService: PhotoService = services.photoService,
    clock: () -> Instant = ::now,
    keycloak: Keycloak = TestRealm.keycloak()
) =
    application {
        configureSerialization()
        configureRouting(
            cartService = services.cartService,
            checkoutService = services.checkoutService,
            adminService = services.adminService,
            returnService = services.returnService,
            deadLetterService = services.deadLetterService,
            entityHistoryService = services.entityHistoryService,
            recordService = services.recordService,
            photoService = photoService,
            showcaseService = services.showcaseService,
            productFamilyService = services.productFamilyService,
            eventFeed = services.eventFeed,
            sessionKey = testSessionKey,
            keycloak = keycloak,
            shopUrl = SHOP_URL,
            clock = clock
        )
    }

/** Where the routes' tests say the shop is */
const val SHOP_URL = "http://shop.test"

/**
 * A client that sends an admin's session cookie with every request, as a signed-in admin's browser does.
 *
 * @param configure anything else the client needs, such as SSE
 * @return the client
 */
fun ApplicationTestBuilder.adminClient(configure: HttpClientConfig<*>.() -> Unit = {}): HttpClient =
    createClient {
        configure()
        defaultRequest { header(HttpHeaders.Cookie, adminCookie()) }
    }
