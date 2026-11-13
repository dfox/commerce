package io.dfox.commerce.domain.catalog.product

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
    fun testCreateStartsAtVersionZero() {
        val product = product()

        assertEquals(0, created().sequenceNumber)
        assertEquals(0, product.version)
        assertEquals(sku("SKU-1"), product.sku)
        assertEquals("Lamp", product.name)
        assertEquals("A lamp", product.description)
        assertEquals(Money.usd(1999).unwrap(), product.price)
    }

    @Test
    fun testCreateReportsEveryProblem() {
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
    fun testSkuCannotContainSpacesOrBeTooLong() {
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
    fun testPriceRules() {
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
    fun testUpdateAppliesTheNewValuesAndKeepsTheSku() {
        val product = product()

        val updated = product.applyEvent(product.edit(ProductTranslations.default("Desk Lamp", "New").unwrap().toInput(), cents(2500)))

        assertEquals(1, updated.version)
        assertEquals(sku("SKU-1"), updated.sku)
        assertEquals("Desk Lamp", updated.name)
        assertEquals("New", updated.description)
        assertEquals(Money.usd(2500).unwrap(), updated.price)
    }

    @Test
    fun testUpdateRejectsAnInvalidPrice() {
        assertEquals(listOf(FieldInvalid("price", Negative(BigDecimal("-0.01")))), problems(product().update(lamp.toInput(), attributes = emptyMap(), price = cents(-1), updatedAt = at)))
    }

    @Test
    fun testCreateReportsTheTranslationsWithTheSkuAndPrice() {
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
    fun testUpdateReportsTheTranslationsWithThePrice() {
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
    fun testKeepsTheTranslationsItIsGiven() {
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
    fun testRejectsEventWithWrongSequenceNumber() {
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
    fun testRejectsEventForAnotherProduct() {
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
    fun testRejectsCreatingAnExistingProduct() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(created())
        }
    }

    @Test
    fun testReplayRebuildsTheProductAsItsEventsLeaveIt() {
        val updated = product().edit(lamp.toInput(), cents(2499))

        assertEquals(product(), Product.replay(listOf(created())))
        assertEquals(product().applyEvent(updated), Product.replay(listOf(created(), updated)))
        assertNull(Product.replay(emptyList()))
    }

    @Test
    fun testReplayRejectsHistoryThatDoesNotStartWithCreation() {
        val updated = product().edit(lamp.toInput(), cents(2499))

        assertFailsWith<IllegalStateException> { Product.replay(listOf(updated)) }
    }

    @Test
    fun testVersionsGivesEveryVersionOldestFirst() {
        val updated = product().edit(lamp.toInput(), cents(2499))
        val second = product().applyEvent(updated)

        assertEquals(listOf(product(), second), Product.versions(listOf(created(), updated)))
        assertEquals(listOf(0, 1), Product.versions(listOf(created(), updated)).map { it.version })
        assertEquals(emptyList(), Product.versions(emptyList()))
    }

    @Test
    fun testChangesSinceReportsTheOldAndNewPriceAndText() {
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
    fun testUpdateThatChangesNothingDecidesNothing() {
        assertNull(product().update(lamp.toInput(), attributes = emptyMap(), price = cents(1999), updatedAt = at).unwrap())
    }

    @Test
    fun testChangesSinceIgnoresAnEditThatChangedNothing() {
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
    fun testChangesSinceMeasuresThePriceToTheOneGiven() {
        val raised = product().applyEvent(product().edit(lamp.toInput(), cents(2499)))

        assertEquals(emptyList(), raised.changesSince(product(), Money.usd(1999).unwrap()))
    }

    @Test
    fun testChangesSinceRejectsAnotherProduct() {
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
    fun testUpdateChangesTheAttributes() {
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
    fun testUpdateGivesNoEventWhenTheAttributesAreTheSameInAnotherOrder() {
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
    fun testCreateReportsABlankAttributeValueUnderItsAttributeAndPlace() {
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
}
