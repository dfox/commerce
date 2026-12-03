package io.dfox.commerce.http

import io.dfox.commerce.service.DomainEventFeed
import io.dfox.commerce.service.backoffice.AdminService
import io.dfox.commerce.service.backoffice.DeadLetterService
import io.dfox.commerce.service.backoffice.EntityHistoryService
import io.dfox.commerce.service.catalog.family.ProductFamilyService
import io.dfox.commerce.service.catalog.photo.PhotoService
import io.dfox.commerce.service.catalog.showcase.ShowcaseService
import io.dfox.commerce.service.sales.cart.CartService
import io.dfox.commerce.service.sales.checkout.CheckoutService
import io.dfox.commerce.service.sales.order.ReturnService
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.service.now
import io.ktor.http.CookieEncoding
import io.ktor.http.encodeCookieValue
import io.ktor.server.sessions.SessionTransportTransformerEncrypt
import io.ktor.server.testing.ApplicationTestBuilder
import io.mockk.mockk
import java.util.Base64
import kotlin.time.Instant

/** A mock of every service the routes call, for a test to say what each one answers */
class MockedServices {
    val cartService = mockk<CartService>()
    val checkoutService = mockk<CheckoutService>()
    val adminService = mockk<AdminService>()
    val returnService = mockk<ReturnService>()
    val deadLetterService = mockk<DeadLetterService>()
    val entityHistoryService = mockk<EntityHistoryService>()
    val photoService = mockk<PhotoService>()
    val productFamilyService = mockk<ProductFamilyService>()
    val showcaseService = mockk<ShowcaseService>()
    val eventFeed = mockk<DomainEventFeed>()
}

/** The key that tests' sessions are sealed with */
val testSessionKey = checkNotNull(SessionKey.parse(Base64.getEncoder().encodeToString(ByteArray(SessionKey.MIN_BYTES) { it.toByte() })))

/**
 * A Cookie header holding a shopper's session, sealed with [testSessionKey] as the server seals one.
 *
 * @param shopperId the shopper
 * @param expiresAt when the session stops working
 * @return the header's value
 */
fun shopperCookie(shopperId: ShopperId, expiresAt: Instant): String {
    val sealed = SessionTransportTransformerEncrypt(testSessionKey.encryption, testSessionKey.signing)
        .transformWrite(ShopperSessionSerializer.serialize(ShopperSession(shopperId, expiresAt)))
    return "$SHOPPER_SESSION=${encodeCookieValue(sealed, CookieEncoding.URI_ENCODING)}"
}

/**
 * The routes, and the JSON they're read and written as, calling [services], or [photoService] in
 * place of its mock where a test needs a real one, with sessions judged by [clock]
 */
fun ApplicationTestBuilder.routesOn(
    services: MockedServices,
    photoService: PhotoService = services.photoService,
    clock: () -> Instant = ::now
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
            photoService = photoService,
            showcaseService = services.showcaseService,
            productFamilyService = services.productFamilyService,
            eventFeed = services.eventFeed,
            sessionKey = testSessionKey,
            clock = clock
        )
    }
