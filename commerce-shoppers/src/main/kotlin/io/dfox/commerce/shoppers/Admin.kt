package io.dfox.commerce.shoppers

import com.github.michaelbull.result.andThen
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.getOrElse
import io.dfox.commerce.api.AdminProduct
import io.dfox.commerce.api.ProductAttributeInput
import io.dfox.commerce.api.ProductText
import io.dfox.commerce.api.UpdateProduct
import java.math.BigDecimal
import java.math.RoundingMode
import java.util.concurrent.atomic.AtomicInteger
import kotlin.random.Random
import kotlin.uuid.Uuid

/**
 * An admin looking after the shop while shoppers buy from it, through [shop]. Each round, they
 * may edit a product, changing its price or its English name, so that shoppers with it in their
 * cart see the change. The run stocks up before shoppers arrive, so the admin needn't restock.
 * Every choice comes from [random].
 *
 * @param shop the shop's API, as the admin uses it
 * @param random where every choice comes from
 */
class Admin(private val shop: Shop, private val random: Random) {

    private companion object {
        const val EDIT = 0.5
        const val PRICE = 0.7
        const val MAX_TRIES = 3
        const val ENGLISH = "en"
        const val NEW = " (new)"
        const val CONFLICT = 409
        val MIN_PRICE: BigDecimal = BigDecimal("0.50")
    }

    /** What the admin has done so far, which the report reads while they work */
    val edited = AtomicInteger()

    /** Edits that lost to another change of the same product, and were made again on top of it */
    val conflicts = AtomicInteger()

    /** Requests the shop failed, such as with a 500, or didn't answer */
    val failures = AtomicInteger()

    /** One round of looking after the shop */
    suspend fun work() {
        if (random.nextDouble() < EDIT) {
            edit()
        }
    }

    /**
     * Edits a product from the first page, sending the version it read. If the product changed
     * since, it reads it again and makes the edit on top of that, as a person would.
     */
    private suspend fun edit() {
        val page = shop.findAdminProducts().getOrElse {
            failures.incrementAndGet()
            null
        }
        val chosen = page?.items?.randomOrNull(random)
        if (chosen != null) {
            edit(chosen.id, if (random.nextDouble() < PRICE) ::repriced else ::renamed, tries = MAX_TRIES)
        }
    }

    /**
     * Reads the product [id] and makes [change] to it, reading it again for each conflict while it
     * has [tries] left.
     */
    private tailrec suspend fun edit(id: Uuid, change: (AdminProduct) -> UpdateProduct, tries: Int) {
        val read = shop.findAdminProduct(id)
        val refusal = read.andThen { product -> shop.updateProduct(product.id, change(product)) }.getError()
        when {
            refusal == null -> edited.incrementAndGet()
            // Only the update can conflict, so a refused read is a failure
            read.isErr || refusal.status != CONFLICT -> failures.incrementAndGet()
            else -> {
                conflicts.incrementAndGet()
                if (tries > 1) {
                    edit(id, change, tries - 1)
                }
            }
        }
    }

    /** [product] at a price up to a tenth higher or lower, never below [MIN_PRICE] */
    private fun repriced(product: AdminProduct): UpdateProduct {
        val factor = BigDecimal.valueOf(random.nextDouble(0.9, 1.1))
        val price = (BigDecimal(product.price.amount) * factor).setScale(2, RoundingMode.HALF_UP).max(MIN_PRICE)
        return product.update(price = price)
    }

    /** [product] with "(new)" added to its English name, or taken off if it has it already */
    private fun renamed(product: AdminProduct): UpdateProduct {
        val english = product.translations.getValue(ENGLISH)
        val name = if (english.name.endsWith(NEW)) english.name.removeSuffix(NEW) else english.name + NEW
        return product.update(translations = product.translations + (ENGLISH to ProductText(name, english.description)))
    }

    /**
     * The change that gives the product [translations] and [price], keeping its attributes and sending
     * the version that was read
     */
    private fun AdminProduct.update(
        translations: Map<String, ProductText> = this.translations,
        price: BigDecimal = BigDecimal(this.price.amount)
    ) =
        UpdateProduct(
            version,
            translations,
            attributes = attributes.map { ProductAttributeInput(it.attributeId, it.values) },
            price
        )
}
