package io.dfox.commerce.http

import io.dfox.commerce.domain.sales.shopper.ShopperRemoved
import io.dfox.commerce.domain.sales.shopper.ShopperSignedIn
import io.dfox.commerce.domain.sales.shopper.NotTheirCart
import io.ktor.client.plugins.cookies.HttpCookies
import io.ktor.http.Cookie
import io.ktor.http.CookieEncoding
import io.ktor.http.Url
import kotlin.uuid.Uuid
import kotlin.test.assertNotEquals
import kotlin.time.Duration.Companion.days
import kotlin.test.assertNotNull
import io.ktor.http.setCookie
import io.ktor.client.plugins.defaultRequest
import io.ktor.client.HttpClient
import io.dfox.commerce.domain.sales.shopper.ShopperVersionConflict
import io.dfox.commerce.domain.sales.shopper.ShopperNotFound
import io.dfox.commerce.domain.sales.shopper.ShopperId
import io.dfox.commerce.domain.sales.shopper.ShopperAlreadyExists
import io.dfox.commerce.domain.sales.shopper.SameCart
import io.dfox.commerce.api.ProductAttribute as ApiProductAttribute
import io.dfox.commerce.api.ProductDetails as ApiProductDetails
import io.dfox.commerce.service.sales.cart.ProductDetailsView
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.Attribute
import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.domain.catalog.showcase.ShowcaseId
import io.dfox.commerce.domain.catalog.showcase.ShowcaseName
import io.dfox.commerce.service.catalog.showcase.ShowcaseServiceError
import io.dfox.commerce.service.catalog.showcase.ShowcaseView
import io.dfox.commerce.api.Showcase as ApiShowcase
import com.github.michaelbull.result.Err
import com.github.michaelbull.result.Ok
import com.fasterxml.jackson.module.kotlin.jacksonTypeRef
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.Page
import io.dfox.commerce.domain.catalog.photo.Photo
import io.dfox.commerce.domain.catalog.photo.pngBytes
import io.dfox.commerce.domain.catalog.attribute.AttributeValue
import io.dfox.commerce.domain.catalog.family.ProductFamily
import io.dfox.commerce.domain.catalog.family.VariantValues
import io.dfox.commerce.domain.catalog.family.ProductFamilyId
import io.dfox.commerce.domain.catalog.product.Product
import io.dfox.commerce.domain.catalog.product.newProduct
import io.dfox.commerce.domain.catalog.product.cents
import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.inventory.published.ReservationId
import io.dfox.commerce.domain.payments.DeclineReason
import io.dfox.commerce.domain.payments.InvalidPaymentMethod
import io.dfox.commerce.domain.payments.PaymentDeclined
import io.dfox.commerce.domain.payments.PaymentMethod
import io.dfox.commerce.domain.payments.PaymentUnavailable
import io.dfox.commerce.domain.sales.cart.Cart
import io.dfox.commerce.domain.sales.cart.CartId
import io.dfox.commerce.domain.sales.cart.CartNotFound
import io.dfox.commerce.domain.sales.cart.CartVersionConflict
import io.dfox.commerce.domain.sales.cart.CheckoutInProgress
import io.dfox.commerce.domain.sales.cart.InvalidQuantity
import io.dfox.commerce.domain.sales.cart.ItemNotInCart
import io.dfox.commerce.domain.sales.cart.ProductVersionNotNewer
import io.dfox.commerce.domain.sales.cart.QuantityLimitExceeded
import io.dfox.commerce.domain.sales.checkout.Checkout
import io.dfox.commerce.domain.sales.checkout.CheckoutClosed
import io.dfox.commerce.domain.sales.checkout.CheckoutCompleting
import io.dfox.commerce.domain.sales.checkout.CheckoutLine
import io.dfox.commerce.domain.sales.checkout.CheckoutNotFound
import io.dfox.commerce.domain.sales.checkout.CheckoutStatus
import io.dfox.commerce.domain.sales.checkout.EndReason
import io.dfox.commerce.domain.sales.published.CheckoutId
import io.dfox.commerce.service.ProductShortage
import io.dfox.commerce.service.catalog.search.ProductFilter
import io.dfox.commerce.service.catalog.search.ProductQuery
import io.dfox.commerce.service.catalog.search.SortLanguage
import io.dfox.commerce.service.coVerifyCalled
import io.dfox.commerce.service.sales.cart.CartItemView
import io.dfox.commerce.service.sales.cart.CartServiceError
import io.dfox.commerce.service.sales.cart.CartView
import io.dfox.commerce.service.sales.cart.FamilyDetailsView
import io.dfox.commerce.service.sales.cart.FamilyListing
import io.dfox.commerce.service.sales.cart.ListingView
import io.dfox.commerce.service.sales.cart.FamilyOption
import io.dfox.commerce.service.sales.cart.ProductView
import io.dfox.commerce.service.sales.checkout.CheckoutServiceError
import io.dfox.commerce.service.sales.checkout.CheckoutView
import io.ktor.client.request.delete
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.request.request
import io.ktor.client.request.post
import io.ktor.client.request.setBody
import io.ktor.client.statement.HttpResponse
import io.ktor.client.statement.bodyAsBytes
import io.ktor.client.statement.bodyAsText
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpMethod
import io.ktor.http.HttpStatusCode
import io.ktor.http.contentType
import io.ktor.server.testing.ApplicationTestBuilder
import io.ktor.server.testing.testApplication
import io.mockk.coEvery
import io.dfox.commerce.domain.sales.cart.CartAlreadyExists
import io.dfox.commerce.domain.sales.cart.CartNotExpired
import io.dfox.commerce.domain.sales.checkout.CheckoutVersionConflict
import io.dfox.commerce.domain.sales.checkout.CheckoutAlreadyExists
import io.dfox.commerce.domain.sales.checkout.CheckoutNotExpired
import io.dfox.commerce.domain.payments.AuthorizationNotFound
import io.dfox.commerce.domain.payments.RefundRefused
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant
import io.dfox.commerce.api.Cart as ApiCart
import io.dfox.commerce.api.Checkout as ApiCheckout
import io.dfox.commerce.api.Page as ApiPage
import io.dfox.commerce.api.Listing as ApiListing
import io.dfox.commerce.api.ListingFamily as ApiListingFamily
import io.dfox.commerce.api.ListingOption as ApiListingOption
import io.dfox.commerce.api.Money as ApiMoney

/** What each of the shop's routes asks of the services, and how it answers, with the services mocked */
class ShopRoutingTest {

    private val services = MockedServices()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    // A lamp at $10.00, named in English and Spanish
    private val lamp = Product.applyCreate(
        Product.create(
            ProductId.random(),
            sku = "LAMP-1",
            texts = mapOf("en" to ProductTextInput("Lamp", "A lamp"), "es" to ProductTextInput("Lámpara", "Una lámpara")),
            attributes = emptyMap(),
            price = cents(1000),
            createdAt = at
        ).unwrap()
    )

    private val shopperId = ShopperId.random()

    // The shopper's, holding 2 lamps
    private val cart = Cart.applyCreate(CartId.random(), shopperId, at).let { cart -> cart.applyEvent(cart.addItem(lamp.id, 0, 2, at).unwrap()) }

    private val cartView = CartView(
        cart,
        items = cart.items.map { item -> CartItemView(item, lamp, lineTotal = Money.usd(2000).unwrap(), changes = emptyList()) },
        total = Money.usd(2000).unwrap()
    )

    // A checkout of the cart's 2 lamps
    private val checkout = Checkout.applyStarted(
        Checkout.create(
            CheckoutId.random(),
            cartId = cart.id,
            cartVersion = 1,
            reservationId = ReservationId.random(),
            lines = listOf(CheckoutLine(lamp.id, 2, Money.usd(1000).unwrap())),
            expiresAt = at + 10.minutes,
            at = at
        )
    )
    private val checkoutView = CheckoutView(checkout, mapOf(lamp.id to lamp))

    private fun routeTest(block: suspend ApplicationTestBuilder.() -> Unit) = testApplication {
        routesOn(services, clock = { at })
        block()
    }

    /** A client whose every request comes from the shopper's session */
    private fun ApplicationTestBuilder.shopper(): HttpClient =
        createClient { defaultRequest { header(HttpHeaders.Cookie, shopperCookie(shopperId, expiresAt = at + 1.days)) } }

    private suspend fun ApplicationTestBuilder.sendJson(path: String, body: String, method: HttpMethod = HttpMethod.Post): HttpResponse =
        shopper().request(path) {
            this.method = method
            contentType(ContentType.Application.Json)
            setBody(body)
        }

    /** Compares the JSON values, so the order of the properties doesn't matter */
    private suspend fun assertErrorBody(status: HttpStatusCode, expected: String, response: HttpResponse) {
        assertEquals(status, response.status)
        assertEquals(commerceObjectMapper.readTree(expected), commerceObjectMapper.readTree(response.bodyAsText()))
    }

    private suspend fun HttpResponse.toCart(): ApiCart = commerceObjectMapper.readValue(bodyAsText(), ApiCart::class.java)

    private suspend fun HttpResponse.toCheckout(): ApiCheckout = commerceObjectMapper.readValue(bodyAsText(), ApiCheckout::class.java)

    @Test
    fun `a photo is served as its type to be kept for good`() = routeTest {
        val id = PhotoId.random()
        val bytes = pngBytes()
        coEvery { services.photoService.findPhoto(id) } returns Photo.of(bytes).unwrap()

        val response = client.get("/photos/$id")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(ContentType.Image.PNG, response.contentType())
        assertEquals("public, max-age=31536000, immutable", response.headers[HttpHeaders.CacheControl])
        assertContentEquals(bytes, response.bodyAsBytes())
    }

    @Test
    fun `an unknown photo is not found`() = routeTest {
        val id = PhotoId.random()
        coEvery { services.photoService.findPhoto(id) } returns null

        assertEquals(HttpStatusCode.NotFound, client.get("/photos/$id").status)
    }

    @Test
    fun `making a cart gives the shopper whose session it is their cart`() = routeTest {
        coEvery { services.cartService.createCart(shopperId, signedIn = false) } returns Ok(cartView)

        val response = shopper().post("/cart")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(cart.id.value, response.toCart().id)
    }

    @Test
    fun `making a cart with no session starts an anonymous shopper's sealed session`() = routeTest {
        coEvery { services.cartService.createCart(any(), signedIn = false) } returns Ok(cartView)

        val response = client.post("/cart")

        assertEquals(HttpStatusCode.OK, response.status)
        val cookie = assertNotNull(response.setCookie().singleOrNull { it.name == SHOPPER_SESSION })
        assertTrue(cookie.httpOnly)
        assertEquals("Lax", cookie.extensions["SameSite"])
        assertEquals(Cart.EXPIRES_AFTER.inWholeSeconds.toInt(), cookie.maxAge)
    }

    @Test
    fun `making a cart for a signed-in shopper says they signed in`() = routeTest {
        val signedIn = createClient { defaultRequest { header(HttpHeaders.Cookie, shopperCookie(shopperId, at + 1.days, signedIn = true)) } }
        coEvery { services.cartService.createCart(shopperId, signedIn = true) } returns Ok(cartView)

        assertEquals(HttpStatusCode.OK, signedIn.post("/cart").status)
    }

    @Test
    fun `an anonymous shopper who has left starts afresh as a new one, whose later requests are theirs`() = routeTest {
        val madeFor = mutableListOf<ShopperId>()
        // MockK hands over a value class's inside
        coEvery { services.cartService.createCart(any(), signedIn = false) } coAnswers { madeFor.add(ShopperId(firstArg<Uuid>())); Ok(cartView) }
        coEvery { services.cartService.createCart(shopperId, signedIn = false) } returns
            Err(CartServiceError.ShopperRefused(ShopperRemoved(shopperId)))
        coEvery { services.cartService.findCart(any()) } coAnswers { madeFor.add(ShopperId(firstArg<Uuid>())); Ok(cartView) }
        val browser = createClient {
            install(HttpCookies) {
                default {
                    val (name, value) = shopperCookie(shopperId, at + 1.days).split('=', limit = 2)
                    addCookie(Url("http://localhost"), Cookie(name, value, encoding = CookieEncoding.RAW, path = "/"))
                }
            }
        }

        assertEquals(HttpStatusCode.OK, browser.post("/cart").status)
        assertEquals(HttpStatusCode.OK, browser.get("/cart").status)

        val fresh = madeFor.first()
        assertNotEquals(shopperId, fresh)
        assertEquals(listOf(fresh, fresh), madeFor)
    }

    @Test
    fun `a shopper's session is started again by each request`() = routeTest {
        coEvery { services.cartService.findCart(shopperId) } returns Ok(cartView)

        val response = shopper().get("/cart")

        assertNotNull(response.setCookie().singleOrNull { it.name == SHOPPER_SESSION })
    }

    @Test
    fun `a session that ran out, was changed or is missing finds no cart`() = routeTest {
        val expired = createClient { defaultRequest { header(HttpHeaders.Cookie, shopperCookie(shopperId, expiresAt = at)) } }
        // Its last two characters replaced with others, whatever they were
        val sealed = shopperCookie(shopperId, at + 1.days)
        val changed = createClient { defaultRequest { header(HttpHeaders.Cookie, sealed.dropLast(2) + if (sealed.endsWith("00")) "11" else "00") } }

        for (visitor in listOf(expired, changed, client)) {
            assertEquals(HttpStatusCode.NotFound, visitor.get("/cart").status)
            assertEquals(HttpStatusCode.NotFound, visitor.post("/cart/checkout").status)
            assertEquals(HttpStatusCode.NotFound, visitor.post("/checkout/${checkout.id}/cancel").status)
        }
        coVerifyCalled(times = 0) { services.cartService.findCart(any()) }
    }

    @Test
    fun `a cart is given with its items named in the reader's language`() = routeTest {
        coEvery { services.cartService.findCart(shopperId) } returns Ok(cartView)

        val response = shopper().get("/cart") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals(HttpStatusCode.OK, response.status)
        val read = response.toCart()
        assertEquals(cart.id.value, read.id)
        assertEquals(listOf("Lámpara"), read.items.map { it.name })
        assertEquals(ApiMoney("20.00", "USD"), read.total)
    }

    @Test
    fun `a shopper with no cart finds none, with no body`() = routeTest {
        coEvery { services.cartService.findCart(shopperId) } returns Err(CartServiceError.NoCart(shopperId))

        val response = shopper().get("/cart")

        assertEquals(HttpStatusCode.NotFound, response.status)
        assertEquals("", response.bodyAsText())
    }

    @Test
    fun `an ID that isn't one is a bad request`() = routeTest {
        assertEquals(HttpStatusCode.BadRequest, shopper().delete("/cart/items/not-a-uuid").status)
    }

    @Test
    fun `products are found in the reader's order with what they asked for`() = routeTest {
        val query = ProductQuery.of("lamp").unwrap()
        coEvery { services.cartService.findListings(SortLanguage.SPANISH, query, ProductFilter.NONE, null) } returns
            Page(listOf(ListingView(lamp, available = 3, family = null)), next = null)

        val response = client.get("/products?q=lamp") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals(HttpStatusCode.OK, response.status)
        val products = commerceObjectMapper.readValue(response.bodyAsText(), jacksonTypeRef<ApiPage<ApiListing>>())
        assertEquals(listOf("Lámpara" to 3), products.items.map { it.name to it.available })
    }

    @Test
    fun `a family is listed by its own name with its lowest price and options`() = routeTest {
        val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color", "es" to "Tono"), at).unwrap())
        val dear = newProduct(ProductId.random(), "Lamp, Black", priceMinorUnits = 1500)
        val cheap = newProduct(ProductId.random(), "Lamp, Red", priceMinorUnits = 1250)
        val family = ProductFamily.applyCreate(
            ProductFamily.create(
                ProductFamilyId.random(),
                mapOf("en" to ProductTextInput("Lamp", "A lamp"), "es" to ProductTextInput("Lámpara", "Una lámpara")),
                listOf(color.id),
                at
            ).unwrap()
        )
        val listing = ListingView(dear, available = 5, FamilyListing(family, listOf(dear, cheap), listOf(FamilyOption(color, listOf(AttributeValue.of("Black").unwrap(), AttributeValue.of("Red").unwrap())))))
        coEvery { services.cartService.findListings(SortLanguage.SPANISH, ProductQuery.EVERY, ProductFilter.NONE, null) } returns
            Page(listOf(listing), next = null)

        val response = client.get("/products") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals(
            ApiListing(
                id = dear.id.value,
                sku = dear.sku.value,
                name = "Lámpara",
                description = "Una lámpara",
                price = ApiMoney("12.50", "USD"),
                available = 5,
                photos = emptyList(),
                family = ApiListingFamily(
                    id = family.id.value,
                    products = listOf(dear.id.value, cheap.id.value),
                    pricesDiffer = true,
                    options = listOf(ApiListingOption(color.id.value, "Tono", 2))
                )
            ),
            commerceObjectMapper.readValue(response.bodyAsText(), jacksonTypeRef<ApiPage<ApiListing>>()).items.single()
        )
    }

    @Test
    fun `a product in a family is found with the family's other products to choose`() = routeTest {
        val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color", "es" to "Tono"), at).unwrap())
        val familyId = ProductFamilyId.random()
        val black = VariantValues.parse(mapOf(color.id to "Black")).unwrap()
        val family = ProductFamily.applyCreate(
            ProductFamily.create(
                familyId,
                mapOf("en" to ProductTextInput("Lamps", "A lamp"), "es" to ProductTextInput("Lámparas", "Una lámpara")),
                listOf(color.id),
                at
            ).unwrap()
        ).let { created -> created.applyEvent(checkNotNull(created.addProduct(lamp.id, black, at).unwrap())) }
        val listing = FamilyListing(family, listOf(lamp), listOf(FamilyOption(color, listOf(AttributeValue.of("Black").unwrap()))))
        coEvery { services.cartService.findProduct(lamp.id) } returns
            Ok(ProductDetailsView(lamp, available = 3, emptyMap(), FamilyDetailsView(listing, mapOf(lamp.id to 3))))

        val response = client.get("/products/${lamp.id}") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals(
            """{"id":"$familyId","name":"Lámparas","description":"Una lámpara",""" +
                """"options":[{"attributeId":"${color.id}","name":"Tono","values":["Black"]}],""" +
                """"products":[{"id":"${lamp.id}","values":{"${color.id}":"Black"},"available":3}]}""",
            commerceObjectMapper.readTree(response.bodyAsText())["family"].toString()
        )
    }

    @Test
    fun `a product is found with its attributes named in the reader's language`() = routeTest {
        val color = Attribute.applyCreate(Attribute.create(AttributeId.random(), mapOf("en" to "Color", "es" to "Color"), at).unwrap())
        val blueLamp = Product.applyCreate(
            Product.create(
                lamp.id,
                sku = "LAMP-1",
                texts = mapOf("en" to ProductTextInput("Lamp", "A lamp"), "es" to ProductTextInput("Lámpara", "Una lámpara")),
                attributes = mapOf(color.id to listOf("Blue")),
                price = cents(1000),
                createdAt = at
            ).unwrap()
        )
        coEvery { services.cartService.findProduct(lamp.id) } returns Ok(ProductDetailsView(blueLamp, available = 3, mapOf(color.id to color), family = null))

        val response = client.get("/products/${lamp.id}") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals(HttpStatusCode.OK, response.status)
        val found = commerceObjectMapper.readValue(response.bodyAsText(), ApiProductDetails::class.java)
        assertEquals("Lámpara" to 3, found.name to found.available)
        assertEquals(listOf(ApiProductAttribute(color.id.value, "Color", listOf("Blue"))), found.attributes)
    }

    @Test
    fun `a product that does not exist is not found`() = routeTest {
        val unknown = ProductId.random()
        coEvery { services.cartService.findProduct(unknown) } returns Err(CartServiceError.ProductNotFound(unknown))

        assertEquals(HttpStatusCode.NotFound, client.get("/products/$unknown").status)
    }

    @Test
    fun `a showcase is found with its products in the reader's language`() = routeTest {
        val showcase = Showcase.applyCreate(Showcase.create(ShowcaseId.random(), ShowcaseName.HOME, emptyList(), at).unwrap())
            .let { created -> created.applyEvent(created.addProduct(lamp.id, at).unwrap()) }
        coEvery { services.showcaseService.findShowcase(ShowcaseName.HOME) } returns
            Ok(ShowcaseView(showcase, listOf(ProductView(lamp, available = 3))))

        val response = client.get("/showcases/home") { header(HttpHeaders.AcceptLanguage, "es") }

        assertEquals(HttpStatusCode.OK, response.status)
        val found = commerceObjectMapper.readValue(response.bodyAsText(), ApiShowcase::class.java)
        assertEquals("home", found.name)
        assertEquals(1, found.version)
        assertEquals(listOf("Lámpara" to 3), found.products.map { it.name to it.available })
    }

    @Test
    fun `a showcase that does not exist or could not is not found`() = routeTest {
        val summer = ShowcaseName.of("summer").unwrap()
        coEvery { services.showcaseService.findShowcase(summer) } returns Err(ShowcaseServiceError.ShowcaseNotFound(summer))

        assertEquals(HttpStatusCode.NotFound, client.get("/showcases/summer").status)
        assertEquals(HttpStatusCode.NotFound, client.get("/showcases/Not%20A%20Name").status)
        coVerifyCalled(times = 0) { services.showcaseService.findShowcase(ShowcaseName.HOME) }
    }

    @Test
    fun `a query that can't be searched for is a bad request saying why`() = routeTest {
        val response = client.get("/products?q=${"x".repeat(ProductQuery.MAX_LENGTH + 1)}")

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("INVALID_QUERY", commerceObjectMapper.readTree(response.bodyAsText())["code"].asText())
    }

    @Test
    fun `timestamps are sent in UTC`() = routeTest {
        coEvery { services.cartService.findCart(shopperId) } returns Ok(cartView)

        assertTrue(shopper().get("/cart").bodyAsText().contains("\"updatedAt\":\"2026-01-01T12:00:00Z\""))
    }

    @Test
    fun `a malformed accept language header falls back to the default rather than failing`() = routeTest {
        coEvery { services.cartService.findListings(SortLanguage.ENGLISH, ProductQuery.EVERY, ProductFilter.NONE, null) } returns
            Page(listOf(ListingView(lamp, available = 3, family = null)), next = null)

        val response = client.get("/products") { header(HttpHeaders.AcceptLanguage, "not a range!!") }

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals("Lamp", commerceObjectMapper.readTree(response.bodyAsText())["items"][0]["name"].asText())
    }

    @Test
    fun `an attribute filter that isn't an ID and a value is a bad request naming it`() = routeTest {
        assertErrorBody(
            HttpStatusCode.BadRequest,
            """{"code":"INVALID_QUERY","problems":[{"field":"attribute","error":"INVALID_UUID","actual":"color"}]}""",
            client.get("/products?attribute=color:Blue")
        )
    }

    @Test
    fun `an attribute filter without a value is a bad request`() = routeTest {
        val response = client.get("/products?attribute=${AttributeId.random()}")

        assertEquals(HttpStatusCode.BadRequest, response.status)
        assertEquals("INVALID_QUERY", commerceObjectMapper.readTree(response.bodyAsText())["code"].asText())
    }

    @Test
    fun `a cursor that can't be read is a bad request`() = routeTest {
        assertEquals(HttpStatusCode.BadRequest, client.get("/products?after=not%20a%20cursor!").status)
    }

    @Test
    fun `a body that can't be read is a bad request`() = routeTest {
        listOf(
            "{}",
            "not json",
            """{"quantity":1}""",
            """{"productId":"not-a-uuid","quantity":1}""",
            """{"productId":"${lamp.id}","quantity":"lots"}"""
        ).forEach { body ->
            assertEquals(HttpStatusCode.BadRequest, sendJson("/cart/items", body).status, body)
        }
        assertEquals(HttpStatusCode.BadRequest, sendJson("/checkout/${checkout.id}/complete", "{}").status)
    }

    @Test
    fun `adding an item asks for it and gives the cart`() = routeTest {
        coEvery { services.cartService.addItem(shopperId, lamp.id, 2) } returns Ok(cartView)

        val response = sendJson("/cart/items", """{"productId":"${lamp.id}","quantity":2}""")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(cart.id.value, response.toCart().id)
    }

    @Test
    fun `a quantity that isn't a whole number is a bad request`() = routeTest {
        val response = sendJson("/cart/items", """{"productId":"${lamp.id}","quantity":1.5}""")

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `cart refusals are answered with their status and error`() = routeTest {
        val refusals = listOf(
            CartServiceError.CartRefused(InvalidQuantity(0)) to (HttpStatusCode.BadRequest to """{"code":"INVALID_QUANTITY","quantity":0}"""),
            CartServiceError.CartRefused(QuantityLimitExceeded(lamp.id, 2, 99)) to
                (HttpStatusCode.BadRequest to """{"code":"QUANTITY_LIMIT_EXCEEDED","existingQuantity":2,"requestedQuantity":99}"""),
            CartServiceError.CartRefused(CartVersionConflict(cart.id, 2, 2)) to (HttpStatusCode.Conflict to """{"code":"CART_CHANGED"}"""),
            CartServiceError.CartRefused(CheckoutInProgress(checkout.id)) to (HttpStatusCode.Conflict to """{"code":"CHECKOUT_IN_PROGRESS"}"""),
            CartServiceError.CartRefused(ProductVersionNotNewer(lamp.id, 1, 1)) to
                (HttpStatusCode.Conflict to """{"code":"CHANGES_ALREADY_ACKNOWLEDGED"}"""),
            CartServiceError.ProductVersionNotFound(lamp.id, 3) to (HttpStatusCode.BadRequest to """{"code":"INVALID_PRODUCT_VERSION"}"""),
            CartServiceError.ProductsNotFound(cart.id, setOf(lamp.id)) to
                (HttpStatusCode.Conflict to """{"code":"PRODUCTS_NOT_FOUND","productIds":["${lamp.id}"]}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.cartService.addItem(shopperId, lamp.id, 2) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, sendJson("/cart/items", """{"productId":"${lamp.id}","quantity":2}"""))
        }
    }

    @Test
    fun `an unknown product or item is not found`() = routeTest {
        coEvery { services.cartService.addItem(shopperId, lamp.id, 2) } returns Err(CartServiceError.ProductNotFound(lamp.id))
        coEvery { services.cartService.removeItem(shopperId, lamp.id) } returns Err(CartServiceError.CartRefused(ItemNotInCart(lamp.id)))

        assertEquals(HttpStatusCode.NotFound, sendJson("/cart/items", """{"productId":"${lamp.id}","quantity":2}""").status)
        assertEquals(HttpStatusCode.NotFound, shopper().delete("/cart/items/${lamp.id}").status)
    }

    @Test
    fun `a shortage names each product in the reader's language`() = routeTest {
        val shortage = ProductShortage(lamp.id, lamp.translations, requested = 5, available = 1)
        coEvery { services.cartService.changeItemQuantity(shopperId, lamp.id, 5) } returns
            Err(CartServiceError.InsufficientStock(listOf(shortage)))

        val response = shopper().request("/cart/items/${lamp.id}") {
            method = HttpMethod.Patch
            header(HttpHeaders.AcceptLanguage, "es")
            contentType(ContentType.Application.Json)
            setBody("""{"quantity":5}""")
        }

        assertErrorBody(
            HttpStatusCode.Conflict,
            """{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"${lamp.id}","name":"Lámpara","available":1}]}""",
            response
        )
    }

    @Test
    fun `changing a quantity acknowledging changes and removing an item each ask for their change`() = routeTest {
        coEvery { services.cartService.changeItemQuantity(shopperId, lamp.id, 3) } returns Ok(cartView)
        coEvery { services.cartService.acknowledgeChanges(shopperId, lamp.id, 1) } returns Ok(cartView)
        coEvery { services.cartService.removeItem(shopperId, lamp.id) } returns Ok(cartView)

        assertEquals(HttpStatusCode.OK, sendJson("/cart/items/${lamp.id}", """{"quantity":3}""", method = HttpMethod.Patch).status)
        assertEquals(HttpStatusCode.OK, sendJson("/cart/items/${lamp.id}/acknowledge", """{"productVersion":1}""").status)
        assertEquals(HttpStatusCode.OK, shopper().delete("/cart/items/${lamp.id}").status)
        coVerifyCalled { services.cartService.changeItemQuantity(shopperId, lamp.id, 3) }
        coVerifyCalled { services.cartService.acknowledgeChanges(shopperId, lamp.id, 1) }
        coVerifyCalled { services.cartService.removeItem(shopperId, lamp.id) }
    }

    @Test
    fun `starting a checkout gives it`() = routeTest {
        coEvery { services.checkoutService.start(shopperId) } returns Ok(checkoutView)

        val response = shopper().post("/cart/checkout")

        assertEquals(HttpStatusCode.OK, response.status)
        assertEquals(checkout.id.value, response.toCheckout().id)
    }

    @Test
    fun `a cart's checkout is given or no content if it has none`() = routeTest {
        coEvery { services.checkoutService.findActive(shopperId) } returns Ok(checkoutView) andThen Ok(null)

        assertEquals(checkout.id.value, shopper().get("/cart/checkout").toCheckout().id)
        assertEquals(HttpStatusCode.NoContent, shopper().get("/cart/checkout").status)
    }

    @Test
    fun `completing pays with the method given`() = routeTest {
        coEvery { services.checkoutService.complete(shopperId, checkout.id, PaymentMethod("pm_card_visa")) } returns Ok(checkoutView)

        val response = sendJson("/checkout/${checkout.id}/complete", """{"paymentMethod":"pm_card_visa"}""")

        assertEquals(HttpStatusCode.OK, response.status)
    }

    @Test
    fun `checkout refusals are answered with their status and error`() = routeTest {
        val refusals = listOf(
            CheckoutServiceError.PaymentRefused(PaymentDeclined(DeclineReason.INSUFFICIENT_FUNDS)) to
                (HttpStatusCode.PaymentRequired to """{"code":"PAYMENT_DECLINED","reason":"INSUFFICIENT_FUNDS"}"""),
            CheckoutServiceError.PaymentRefused(InvalidPaymentMethod("pm_card_unknown")) to
                (HttpStatusCode.BadRequest to """{"code":"INVALID_PAYMENT_METHOD"}"""),
            CheckoutServiceError.PaymentRefused(PaymentUnavailable) to
                (HttpStatusCode.ServiceUnavailable to """{"code":"PAYMENT_UNAVAILABLE"}"""),
            CheckoutServiceError.CheckoutRefused(CheckoutCompleting(checkout.id)) to
                (HttpStatusCode.Conflict to """{"code":"CHECKOUT_IN_PROGRESS"}"""),
            CheckoutServiceError.CheckoutRefused(CheckoutClosed(CheckoutStatus.Completed)) to
                (HttpStatusCode.Conflict to """{"code":"CHECKOUT_COMPLETED"}"""),
            CheckoutServiceError.CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.CANCELLED))) to
                (HttpStatusCode.Conflict to """{"code":"CHECKOUT_CANCELLED"}"""),
            CheckoutServiceError.CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.EXPIRED))) to
                (HttpStatusCode.Conflict to """{"code":"CHECKOUT_EXPIRED"}"""),
            CheckoutServiceError.CheckoutRefused(CheckoutClosed(CheckoutStatus.Ended(EndReason.CART_CHANGED))) to
                (HttpStatusCode.Conflict to """{"code":"CART_CHANGED"}"""),
            CheckoutServiceError.ProductsNotFound(cart.id, setOf(lamp.id)) to
                (HttpStatusCode.Conflict to """{"code":"PRODUCTS_NOT_FOUND","productIds":["${lamp.id}"]}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.checkoutService.complete(shopperId, checkout.id, PaymentMethod("pm_card_visa")) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, sendJson("/checkout/${checkout.id}/complete", """{"paymentMethod":"pm_card_visa"}"""))
        }
    }

    @Test
    fun `starting refusals are answered with their status and error`() = routeTest {
        val refusals = listOf(
            CheckoutServiceError.CartEmpty(cart.id) to (HttpStatusCode.Conflict to """{"code":"CART_EMPTY"}"""),
            CheckoutServiceError.CheckoutStarting(cart.id) to (HttpStatusCode.Conflict to """{"code":"CHECKOUT_IN_PROGRESS"}"""),
            CheckoutServiceError.CartRefused(CartVersionConflict(cart.id, 2, 2)) to (HttpStatusCode.Conflict to """{"code":"CART_CHANGED"}""")
        )
        for ((error, answer) in refusals) {
            coEvery { services.checkoutService.start(shopperId) } returns Err(error)

            val (status, body) = answer
            assertErrorBody(status, body, shopper().post("/cart/checkout"))
        }
    }

    @Test
    fun `an unknown checkout is not found`() = routeTest {
        coEvery { services.checkoutService.cancel(shopperId, checkout.id) } returns Err(CheckoutServiceError.CheckoutRefused(CheckoutNotFound(checkout.id)))

        assertEquals(HttpStatusCode.NotFound, shopper().post("/checkout/${checkout.id}/cancel").status)
    }

    @Test
    fun `cancelling gives the ended checkout`() = routeTest {
        val cancelled = checkout.applyEvent(checkout.cancel(at).unwrap())
        coEvery { services.checkoutService.cancel(shopperId, checkout.id) } returns Ok(CheckoutView(cancelled, mapOf(lamp.id to lamp)))

        assertEquals(checkout.id.value, shopper().post("/checkout/${checkout.id}/cancel").toCheckout().id)
    }

    @Test
    fun `facets for a query that can't be searched for are a bad request`() = routeTest {
        val response = client.get("/products/facets?q=${"x".repeat(ProductQuery.MAX_LENGTH + 1)}")

        assertEquals(HttpStatusCode.BadRequest, response.status)
    }

    @Test
    fun `the checkout of a shopper with no cart is not found`() = routeTest {
        coEvery { services.checkoutService.findActive(shopperId) } returns Err(CheckoutServiceError.NoCart(shopperId))

        assertEquals(HttpStatusCode.NotFound, shopper().get("/cart/checkout").status)
    }

    @Test
    fun `a checkout's shortage names each product in the reader's language`() = routeTest {
        val shortage = ProductShortage(lamp.id, lamp.translations, requested = 2, available = 1)
        coEvery { services.checkoutService.start(shopperId) } returns Err(CheckoutServiceError.InsufficientStock(listOf(shortage)))

        val response = shopper().post("/cart/checkout") { header(HttpHeaders.AcceptLanguage, "es") }

        assertErrorBody(
            HttpStatusCode.Conflict,
            """{"code":"INSUFFICIENT_STOCK","shortages":[{"productId":"${lamp.id}","name":"Lámpara","available":1}]}""",
            response
        )
    }

    @Test
    fun `a shopper given a cart by another request first is told the cart changed`() = routeTest {
        for (error in listOf(ShopperAlreadyExists(shopperId), ShopperVersionConflict(shopperId, 1, 1))) {
            coEvery { services.cartService.createCart(shopperId, signedIn = false) } returns Err(CartServiceError.ShopperRefused(error))

            assertErrorBody(HttpStatusCode.Conflict, """{"code":"CART_CHANGED"}""", shopper().post("/cart"))
        }
    }

    @Test
    fun `a cart refusal no request can get is a bug answered as a server error`() = routeTest {
        val bugs = listOf(
            CartServiceError.CartRefused(CartAlreadyExists(cart.id)),
            CartServiceError.CartRefused(CartNotExpired(cart.id, at)),
            CartServiceError.ShopperRefused(SameCart(cart.id)),
            CartServiceError.ShopperRefused(ShopperNotFound(shopperId)),
            CartServiceError.ShopperRefused(ShopperSignedIn(shopperId)),
            CartServiceError.ShopperRefused(NotTheirCart(cart.id)),
            CartServiceError.CartExpiryFailed(at, IllegalStateException("Store unreachable"))
        )
        for (error in bugs) {
            coEvery { services.cartService.createCart(shopperId, signedIn = false) } returns Err(error)

            assertEquals(HttpStatusCode.InternalServerError, shopper().post("/cart").status, error.toString())
        }
    }

    @Test
    fun `a checkout refusal no request can get is a bug answered as a server error`() = routeTest {
        val cause = IllegalStateException("Store unreachable")
        val bugs = listOf(
            CheckoutServiceError.CheckoutExpiryFailed(at, cause),
            CheckoutServiceError.CompletionRecoveryFailed(at, cause),
            CheckoutServiceError.PaidCheckoutNotCompleting(checkout.id, CheckoutStatus.Active),
            CheckoutServiceError.CheckoutRefused(CheckoutVersionConflict(checkout.id, 1, 1)),
            CheckoutServiceError.CheckoutRefused(CheckoutAlreadyExists(checkout.id)),
            CheckoutServiceError.CheckoutRefused(CheckoutNotExpired(checkout.id, at)),
            CheckoutServiceError.CheckoutRefused(CheckoutClosed(CheckoutStatus.Active)),
            CheckoutServiceError.CheckoutRefused(CheckoutClosed(CheckoutStatus.Completing)),
            CheckoutServiceError.PaymentRefused(AuthorizationNotFound("auth-1")),
            CheckoutServiceError.PaymentRefused(RefundRefused("capture-1"))
        )
        for (error in bugs) {
            coEvery { services.checkoutService.cancel(shopperId, checkout.id) } returns Err(error)

            assertEquals(HttpStatusCode.InternalServerError, shopper().post("/checkout/${checkout.id}/cancel").status, error.toString())
        }
    }
}
