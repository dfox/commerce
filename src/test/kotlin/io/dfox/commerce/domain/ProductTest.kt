package io.dfox.commerce.domain

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.unwrap
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Instant
import kotlin.uuid.Uuid

class ProductTest {

    private val id = Uuid.random()
    private val at = Instant.parse("2026-01-01T12:00:00Z")

    private fun created() = Product.create(id, "SKU-1", ProductTranslations.default("Lamp", "A lamp"), 1999, at).unwrap()

    private fun product() = Product.applyCreate(created())

    private fun problems(result: Result<*, ProductError>) =
        (result.getError() as InvalidProduct).problems

    @Test
    fun testCreateStartsAtVersionZero() {
        val product = product()

        assertEquals(0, created().sequenceNumber)
        assertEquals(0, product.version)
        assertEquals("SKU-1", product.sku)
        assertEquals("Lamp", product.name)
        assertEquals("A lamp", product.description)
        assertEquals(Money.usd(1999), product.price)
    }

    @Test
    fun testCreateReportsEveryProblem() {
        assertEquals(
            listOf(
                ProductProblem.INVALID_SKU,
                ProductProblem.INVALID_NAME,
                ProductProblem.INVALID_DESCRIPTION,
                ProductProblem.INVALID_PRICE
            ),
            problems(Product.create(id, "", ProductTranslations.default(" ", "x".repeat(2001)), -1, at))
        )
    }

    @Test
    fun testSkuCannotContainSpacesOrBeTooLong() {
        listOf("has space", "x".repeat(Product.MAX_SKU_LENGTH + 1)).forEach { sku ->
            assertEquals(
                listOf(ProductProblem.INVALID_SKU),
                problems(Product.create(id, sku, ProductTranslations.default("Lamp", ""), 1, at))
            )
        }
    }

    @Test
    fun testNameCannotBeTooLong() {
        assertEquals(
            listOf(ProductProblem.INVALID_NAME),
            problems(Product.create(id, "SKU", ProductTranslations.default("x".repeat(Product.MAX_NAME_LENGTH + 1), ""), 1, at))
        )
    }

    @Test
    fun testPriceLimits() {
        val _ = Product.create(id, "SKU", ProductTranslations.default("Free", ""), 0, at).unwrap()
        val _ = Product.create(id, "SKU", ProductTranslations.default("Dear", ""), Product.MAX_PRICE_MINOR_UNITS, at).unwrap()

        assertEquals(
            listOf(ProductProblem.INVALID_PRICE),
            problems(Product.create(id, "SKU", ProductTranslations.default("Lamp", ""), Product.MAX_PRICE_MINOR_UNITS + 1, at))
        )
    }

    @Test
    fun testLargestPriceAtLargestQuantityDoesNotOverflow() {
        val lineTotal = Money.usd(Product.MAX_PRICE_MINOR_UNITS) * Cart.MAX_QUANTITY

        assertEquals(Product.MAX_PRICE_MINOR_UNITS * Cart.MAX_QUANTITY, lineTotal.minorUnits)
    }

    @Test
    fun testUpdateAppliesTheNewValuesAndKeepsTheSku() {
        val product = product()

        val updated = product.applyEvent(product.update(ProductTranslations.default("Desk Lamp", "New"), 2500, at).unwrap())

        assertEquals(1, updated.version)
        assertEquals("SKU-1", updated.sku)
        assertEquals("Desk Lamp", updated.name)
        assertEquals("New", updated.description)
        assertEquals(Money.usd(2500), updated.price)
    }

    @Test
    fun testUpdateReportsEveryProblem() {
        assertEquals(
            listOf(ProductProblem.INVALID_NAME, ProductProblem.INVALID_PRICE),
            problems(product().update(ProductTranslations.default("", ""), -1, at))
        )
    }

    private val spanish = Language.of("es")

    @Test
    fun testKeepsTheTranslationsItIsGiven() {
        val translations = ProductTranslations(
            mapOf(Language.DEFAULT to ProductText("Lamp", "A lamp"), spanish to ProductText("Lámpara", "Una lámpara"))
        )

        val created = Product.applyCreate(Product.create(id, "SKU", translations, 1, at).unwrap())
        val updated = product().applyEvent(product().update(translations, 1, at).unwrap())

        assertEquals(translations, created.translations)
        assertEquals(translations, updated.translations)
        assertEquals("Lamp", updated.name)
        assertEquals("A lamp", updated.description)
    }

    @Test
    fun testTheDefaultLanguageIsRequired() {
        val translations = ProductTranslations(mapOf(spanish to ProductText("Lámpara", "")))

        assertEquals(listOf(ProductProblem.INVALID_NAME), problems(Product.create(id, "SKU", translations, 1, at)))
        assertEquals(listOf(ProductProblem.INVALID_NAME), problems(product().update(translations, 1, at)))
    }

    @Test
    fun testEveryTranslationIsValidated() {
        val translations = ProductTranslations(
            mapOf(
                Language.DEFAULT to ProductText("Lamp", ""),
                spanish to ProductText(" ", "x".repeat(Product.MAX_DESCRIPTION_LENGTH + 1))
            )
        )

        assertEquals(
            listOf(ProductProblem.INVALID_NAME, ProductProblem.INVALID_DESCRIPTION),
            problems(product().update(translations, 1, at))
        )
    }

    @Test
    fun testRejectsAnInvalidLanguage() {
        val translations = ProductTranslations(
            mapOf(Language.DEFAULT to ProductText("Lamp", ""), Language.of("not a language") to ProductText("Lamp", ""))
        )

        assertEquals(listOf(ProductProblem.INVALID_LANGUAGE), problems(product().update(translations, 1, at)))
    }

    @Test
    fun testRejectsEventWithWrongSequenceNumber() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(ProductUpdated(id, 2, at, ProductTranslations.default("Lamp", ""), Money.usd(1)))
        }
    }

    @Test
    fun testRejectsEventForAnotherProduct() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(ProductUpdated(Uuid.random(), 1, at, ProductTranslations.default("Lamp", ""), Money.usd(1)))
        }
    }

    @Test
    fun testRejectsInvalidValuesInAnEvent() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(ProductUpdated(id, 1, at, ProductTranslations.default(" ", ""), Money.usd(1)))
        }
    }

    @Test
    fun testRejectsCreatingAnExistingProduct() {
        assertFailsWith<IllegalStateException> {
            product().applyEvent(created())
        }
    }
}
