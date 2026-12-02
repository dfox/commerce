package io.dfox.commerce.domain.catalog.product

import io.dfox.commerce.domain.catalog.published.PhotoId
import io.dfox.commerce.domain.catalog.published.Sku
import io.dfox.commerce.domain.catalog.published.ProductTranslations
import io.dfox.commerce.domain.catalog.published.ProductTextInput
import io.dfox.commerce.domain.catalog.published.ProductText
import io.dfox.commerce.domain.catalog.published.ProductId
import io.dfox.commerce.validation.FieldInvalid
import io.dfox.commerce.validation.MissingKey
import io.dfox.commerce.validation.MalformedLanguageTag
import io.dfox.commerce.validation.Required
import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import io.dfox.commerce.validation.MaxDecimalPlacesExceeded
import io.dfox.commerce.validation.MaxLengthExceeded
import io.dfox.commerce.validation.Negative
import io.dfox.commerce.validation.PatternMismatch
import io.dfox.commerce.validation.ValidationError
import io.dfox.commerce.validation.ValidationErrors
import java.util.Locale
import java.math.BigDecimal
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.time.Instant
import io.dfox.commerce.domain.Money
import io.dfox.commerce.domain.catalog.attribute.AttributeId
import io.dfox.commerce.domain.catalog.attribute.AttributeValue

class ProductTest {

    private val id = ProductId.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private val lamp = ProductTranslations.default("Lamp", "A lamp").unwrap()

    private fun created() = Product.create(
        id,
        sku = "SKU-1",
        texts = lamp.toInput(),
        attributes = emptyMap(),
        price = cents(1999),
        createdAt = at
    ).unwrap()

    private fun product() = Product.applyCreate(created())

    /** The event that updating [product] gives, which changes something */
    private fun Product.edit(texts: Map<String, ProductTextInput>, price: BigDecimal): ProductUpdated =
        assertNotNull(update(texts, attributes = emptyMap(), price, updatedAt = at).unwrap())

    private fun problems(result: Result<*, List<ValidationError>>) = result.getError()

    @Test
    fun `create starts at version zero`() {
        val product = product()

        assertEquals(0, created().sequenceNumber)
        assertEquals(0, product.version)
        assertEquals(sku("SKU-1"), product.sku)
        assertEquals("Lamp", product.name)
        assertEquals("A lamp", product.description)
        assertEquals(Money.usd(1999).unwrap(), product.price)
    }

    @Test
    fun `create reports every problem`() {
        assertEquals(
            listOf(FieldInvalid("sku", PatternMismatch("\\S+", "")), FieldInvalid("price", Negative(BigDecimal("-0.01")))),
            problems(
                Product.create(
                    id,
                    sku = "",
                    texts = lamp.toInput(),
                    attributes = emptyMap(),
                    price = cents(-1),
                    createdAt = at
                )
            )
        )
    }

    @Test
    fun `SKU cannot contain spaces or be too long`() {
        val tooLong = "x".repeat(Sku.MAX_LENGTH + 1)

        assertEquals(listOf(FieldInvalid("sku", PatternMismatch("\\S+", "has space"))), problems(
            Product.create(
                id,
                sku = "has space",
                texts = lamp.toInput(),
                attributes = emptyMap(),
                price = cents(1),
                createdAt = at
            )
        ))
        assertEquals(
            listOf(FieldInvalid("sku", MaxLengthExceeded(Sku.MAX_LENGTH, tooLong.length))),
            problems(
                Product.create(
                    id,
                    sku = tooLong,
                    texts = lamp.toInput(),
                    attributes = emptyMap(),
                    price = cents(1),
                    createdAt = at
                )
            )
        )
    }

    @Test
    fun `price rules`() {
        val _ = Product.create(
            id,
            sku = "SKU",
            texts = lamp.toInput(),
            attributes = emptyMap(),
            price = cents(0),
            createdAt = at
        ).unwrap()
        val dear = Product.create(
            id,
            sku = "SKU",
            texts = lamp.toInput(),
            attributes = emptyMap(),
            price = BigDecimal("98765432109876543210.99"),
            createdAt = at
        ).unwrap()

        assertEquals(BigDecimal("98765432109876543210.99"), dear.price.amount)
        assertEquals(listOf(FieldInvalid("price", Negative(BigDecimal("-0.01")))), problems(
            Product.create(
                id,
                sku = "SKU",
                texts = lamp.toInput(),
                attributes = emptyMap(),
                price = BigDecimal("-0.01"),
                createdAt = at
            )
        ))
        assertEquals(listOf(FieldInvalid("price", MaxDecimalPlacesExceeded(2, 3))), problems(
            Product.create(
                id,
                sku = "SKU",
                texts = lamp.toInput(),
                attributes = emptyMap(),
                price = BigDecimal("19.999"),
                createdAt = at
            )
        ))
    }

    @Test
    fun `update applies the new values and keeps the SKU`() {
        val product = product()

        val updated = product.applyEvent(product.edit(ProductTranslations.default("Desk Lamp", "New").unwrap().toInput(), cents(2500)))

        assertEquals(1, updated.version)
        assertEquals(sku("SKU-1"), updated.sku)
        assertEquals("Desk Lamp", updated.name)
        assertEquals("New", updated.description)
        assertEquals(Money.usd(2500).unwrap(), updated.price)
    }

    @Test
    fun `update rejects an invalid price`() {
        assertEquals(listOf(FieldInvalid("price", Negative(BigDecimal("-0.01")))), problems(product().update(lamp.toInput(), attributes = emptyMap(), price = cents(-1), updatedAt = at)))
    }

    @Test
    fun `create reports the translations with the SKU and price`() {
        val texts = mapOf("en" to ProductTextInput(" ", "A description"), "en_US" to ProductTextInput("Lamp", "A description"))

        assertEquals(
            listOf(
                FieldInvalid("sku", PatternMismatch("\\S+", "")),
                FieldInvalid(
                    "translations",
                    ValidationErrors(
                        listOf(
                            FieldInvalid("en", FieldInvalid("name", Required)),
                            FieldInvalid("en_US", MalformedLanguageTag("en_US"))
                        )
                    )
                ),
                FieldInvalid("price", Negative(BigDecimal("-0.01")))
            ),
            problems(
                Product.create(
                    id,
                    sku = "",
                    texts,
                    attributes = emptyMap(),
                    price = cents(-1),
                    createdAt = at
                )
            )
        )
    }

    @Test
    fun `update reports the translations with the price`() {
        val texts = mapOf("es" to ProductTextInput("Lámpara", "A description"))

        assertEquals(
            listOf(
                FieldInvalid("translations", ValidationErrors(listOf(MissingKey(ProductTranslations.DEFAULT_LOCALE)))),
                FieldInvalid("price", Negative(BigDecimal("-0.01")))
            ),
            problems(product().update(texts, attributes = emptyMap(), price = cents(-1), updatedAt = at))
        )
    }

    private val spanish = Locale.forLanguageTag("es")

    @Test
    fun `keeps the translations it is given`() {
        val translations = ProductTranslations.of(
            mapOf(
                ProductTranslations.DEFAULT_LOCALE to ProductText.of("Lamp", "A lamp").unwrap(),
                spanish to ProductText.of("Lámpara", "Una lámpara").unwrap()
            )
        ).unwrap()

        val created = Product.applyCreate(
            Product.create(
                id,
                sku = "SKU",
                texts = translations.toInput(),
                attributes = emptyMap(),
                price = cents(1),
                createdAt = at
            ).unwrap()
        )
        val updated = product().applyEvent(product().edit(translations.toInput(), cents(1)))

        assertEquals(translations, created.translations)
        assertEquals(translations, updated.translations)
        assertEquals("Lamp", updated.name)
        assertEquals("A lamp", updated.description)
    }

    @Test
    fun `rejects event with wrong sequence number`() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(
                ProductUpdated(
                    productId = id,
                    sequenceNumber = 2,
                    createdAt = at,
                    translations = lamp,
                    attributes = ProductAttributes.NONE,
                    price = Money.usd(1).unwrap()
                )
            )
        }
    }

    @Test
    fun `rejects event for another product`() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(
                ProductUpdated(
                    productId = ProductId.random(),
                    sequenceNumber = 1,
                    createdAt = at,
                    translations = lamp,
                    attributes = ProductAttributes.NONE,
                    price = Money.usd(1).unwrap()
                )
            )
        }
    }

    @Test
    fun `rejects creating an existing product`() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(created())
        }
    }

    @Test
    fun `replay rebuilds the product as its events leave it`() {
        val updated = product().edit(lamp.toInput(), cents(2499))

        assertEquals(product(), Product.replay(listOf(created())))
        assertEquals(product().applyEvent(updated), Product.replay(listOf(created(), updated)))
        assertNull(Product.replay(emptyList()))
    }

    @Test
    fun `replay rejects history that does not start with creation`() {
        val updated = product().edit(lamp.toInput(), cents(2499))

        assertFailsWith<IllegalStateException> { Product.replay(listOf(updated)) }
    }

    @Test
    fun `versions gives every version oldest first`() {
        val updated = product().edit(lamp.toInput(), cents(2499))
        val second = product().applyEvent(updated)

        assertEquals(listOf(product(), second), Product.versions(listOf(created(), updated)))
        assertEquals(listOf(0, 1), Product.versions(listOf(created(), updated)).map { it.version })
        assertEquals(emptyList(), Product.versions(emptyList()))
    }

    @Test
    fun `changes since reports the old and new price and text`() {
        val deskLamp = ProductTranslations.default("Desk Lamp", "A lamp").unwrap()
        val changed = product().applyEvent(product().edit(deskLamp.toInput(), cents(2499)))

        assertEquals(
            listOf(
                ProductChange.PriceChanged(Money.usd(1999).unwrap(), Money.usd(2499).unwrap()),
                ProductChange.TranslationsChanged(lamp, deskLamp)
            ),
            changed.changesSince(product())
        )
    }

    @Test
    fun `update that changes nothing decides nothing`() {
        assertNull(product().update(lamp.toInput(), attributes = emptyMap(), price = cents(1999), updatedAt = at).unwrap())
    }

    @Test
    fun `changes since ignores an edit that changed nothing`() {
        // Such an edit could be recorded before an unchanged update gave no event
        val unchanged = ProductUpdated(
            id,
            sequenceNumber = 1,
            createdAt = at,
            translations = lamp,
            attributes = ProductAttributes.NONE,
            price = Money.usd(1999).unwrap()
        )
        val saved = product().applyEvent(unchanged)

        assertEquals(1, saved.version)
        assertEquals(emptyList(), saved.changesSince(product()))
    }

    @Test
    fun `changes since measures the price to the one given`() {
        val raised = product().applyEvent(product().edit(lamp.toInput(), cents(2499)))

        assertEquals(emptyList(), raised.changesSince(product(), Money.usd(1999).unwrap()))
    }

    @Test
    fun `changes since rejects another product`() {
        val other = Product.applyCreate(
            Product.create(
                id = ProductId.random(),
                sku = "SKU-2",
                texts = lamp.toInput(),
                attributes = emptyMap(),
                price = cents(1999),
                createdAt = at
            ).unwrap()
        )

        assertFailsWith<IllegalArgumentException> { product().changesSince(other) }
    }

    @Test
    fun `update changes the attributes`() {
        val color = AttributeId.random()
        val event = assertNotNull(
            product().update(
                lamp.toInput(),
                attributes = mapOf(color to listOf("Blue", "Red")),
                price = cents(1999),
                updatedAt = at
            ).unwrap()
        )

        assertEquals(
            mapOf(color to setOf(AttributeValue.of("Blue").unwrap(), AttributeValue.of("Red").unwrap())),
            product().applyEvent(event).attributes.byAttribute
        )
    }

    @Test
    fun `update gives no event when the attributes are the same in another order`() {
        val color = AttributeId.random()
        val colored = product().applyEvent(
            assertNotNull(
                product().update(
                    lamp.toInput(),
                    attributes = mapOf(color to listOf("Blue", "Red")),
                    price = cents(1999),
                    updatedAt = at
                ).unwrap()
            )
        )

        assertNull(
            colored.update(
                lamp.toInput(),
                attributes = mapOf(color to listOf(" Red ", "Blue")),
                price = cents(1999),
                updatedAt = at
            ).unwrap()
        )
    }

    @Test
    fun `create reports a blank attribute value under its attribute and place`() {
        val color = AttributeId.random()

        assertEquals(
            listOf(FieldInvalid("attributes", ValidationErrors(listOf(FieldInvalid(color.toString(), FieldInvalid("1", Required)))))),
            problems(
                Product.create(
                    id,
                    sku = "SKU-1",
                    texts = lamp.toInput(),
                    attributes = mapOf(color to listOf("Blue", " ")),
                    price = cents(1999),
                    createdAt = at
                )
            )
        )
    }

    /** [product] with [photos] added in order */
    private fun withPhotos(photos: List<PhotoId>): Product =
        photos.fold(product()) { product, photo -> product.applyEvent(product.addPhoto(photo, at).unwrap()) }

    @Test
    fun `a photo is added after the others so the first stays the main one`() {
        val first = PhotoId.random()
        val second = PhotoId.random()

        val product = withPhotos(listOf(first, second))

        assertEquals(listOf(first, second), product.photos)
        assertEquals(2, product.version)
    }

    @Test
    fun `a photo cannot be added twice`() {
        val photo = PhotoId.random()

        assertEquals(PhotoAlreadyAdded(id, photo), withPhotos(listOf(photo)).addPhoto(photo, at).getError())
    }

    @Test
    fun `a product holds at most its limit of photos`() {
        val full = withPhotos(List(Product.MAX_PHOTOS) { PhotoId.random() })

        assertEquals(PhotoLimitReached(id, Product.MAX_PHOTOS), full.addPhoto(PhotoId.random(), at).getError())
    }

    @Test
    fun `removing a photo keeps the others in order`() {
        val first = PhotoId.random()
        val second = PhotoId.random()
        val third = PhotoId.random()
        val product = withPhotos(listOf(first, second, third))

        val removed = product.removePhoto(second, at).unwrap()

        assertEquals(ProductPhotoRemoved(id, sequenceNumber = 4, createdAt = at, second), removed)
        assertEquals(listOf(first, third), product.applyEvent(removed).photos)
    }

    @Test
    fun `only a photo the product has can be removed`() {
        val photo = PhotoId.random()

        assertEquals(PhotoNotOnProduct(id, photo), product().removePhoto(photo, at).getError())
    }

    @Test
    fun `reordering shows the photos in the new order`() {
        val first = PhotoId.random()
        val second = PhotoId.random()
        val product = withPhotos(listOf(first, second))

        val reordered = assertNotNull(product.reorderPhotos(listOf(second, first), at).unwrap())

        assertEquals(listOf(second, first), product.applyEvent(reordered).photos)
    }

    @Test
    fun `reordering into the same order decides nothing`() {
        val first = PhotoId.random()
        val second = PhotoId.random()

        assertNull(withPhotos(listOf(first, second)).reorderPhotos(listOf(first, second), at).unwrap())
    }

    @Test
    fun `a new order must hold each photo once and nothing else`() {
        val first = PhotoId.random()
        val second = PhotoId.random()
        val other = PhotoId.random()
        val product = withPhotos(listOf(first, second))

        listOf(listOf(first), listOf(first, first), listOf(first, other), listOf(first, second, other)).forEach { order ->
            assertEquals(PhotoOrderMismatch(id, listOf(first, second), order), product.reorderPhotos(order, at).getError())
        }
    }

    @Test
    fun `a stored product with a negative version, too many photos or a photo twice cannot be restored`() {
        val product = product()
        val photo = PhotoId.random()
        fun restore(version: Int = 0, photos: List<PhotoId> = emptyList()) =
            Product.restore(
                id,
                version,
                product.sku,
                product.translations,
                product.attributes,
                product.price,
                photos,
                familyId = null
            )

        assertFailsWith<IllegalArgumentException> { restore(version = -1) }
        assertFailsWith<IllegalArgumentException> { restore(photos = List(Product.MAX_PHOTOS + 1) { PhotoId.random() }) }
        assertFailsWith<IllegalArgumentException> { restore(photos = listOf(photo, photo)) }
    }
}
