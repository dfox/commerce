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
import io.ktor.server.testing.ApplicationTestBuilder
import io.mockk.mockk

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

/**
 * The routes, and the JSON they're read and written as, calling [services], or [photoService] in
 * place of its mock where a test needs a real one
 */
fun ApplicationTestBuilder.routesOn(services: MockedServices, photoService: PhotoService = services.photoService) =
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
            eventFeed = services.eventFeed
        )
    }
