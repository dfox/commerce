package io.dfox.commerce.shoppers

import com.github.michaelbull.result.Result
import com.github.michaelbull.result.getError
import com.github.michaelbull.result.getOrElse
import com.github.michaelbull.result.onOk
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
 * go through the catalog and restock every product that shoppers are buying the last of, and now
 * and then edit a product, changing its price or its English name, so that shoppers with it in their cart see
 * the change. Every choice comes from [random].
 */
class Admin(private val shop: Shop, private val random: Random) {

    /** What the admin has done so far, which the report reads while they work */
    val restocked = AtomicInteger()
    val edited = AtomicInteger()

    /** Edits that lost to another change of the same product, and were made again on top of it */
    val conflicts = AtomicInteger()

    /** Requests the shop failed, such as with a 500, or didn't answer */
    val failures = AtomicInteger()

    // How many of each product were available when the admin first saw it. The shop is seeded
    // with some products low or sold out on purpose, to show how the shop looks for them, so only
    // a product that has sold since is restocked.
    private val firstSeen = mutableMapOf<Uuid, Int>()

    /** One round of looking after the shop */
    suspend fun work() {
        restockWhatIsLow()
        if (random.nextDouble() < EDIT) {
            edit()
        }
    }

    /** Reads every page of the catalog, and receives stock for each product that has sold down to a little */
    private suspend fun restockWhatIsLow() {
        var after: String? = null
        do {
            val page = shop.findAdminProducts(after).getOrElse {
                failures.incrementAndGet()
                return
            }
            val sold = page.items.filter { product ->
                val available = product.stock.available
                available < LOW && available < firstSeen.getOrPut(product.id) { available }
            }
            sold.forEach { product ->
                shop.receiveStock(product.id, RESTOCK)
                    .onOk { restocked.incrementAndGet() }
                    .onFailure()
            }
            after = page.next
        } while (after != null)
    }

    /**
     * Edits a product from the first page, sending the version it read. If the product changed
     * since, it reads it again and makes the edit on top of that, as a person would.
     */
    private suspend fun edit() {
        val chosen = shop.findAdminProducts().getOrElse {
            failures.incrementAndGet()
            return
        }.items.randomOrNull(random) ?: return
        val change = if (random.nextDouble() < PRICE) ::repriced else ::renamed
        repeat(MAX_TRIES) {
            val product = shop.findAdminProduct(chosen.id).getOrElse {
                failures.incrementAndGet()
                return
            }
            val refusal = shop.updateProduct(product.id, change(product)).getError()
            if (refusal == null) {
                edited.incrementAndGet()
                return
            }
            if (refusal.status != CONFLICT) {
                failures.incrementAndGet()
                return
            }
            conflicts.incrementAndGet()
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

    /** Counts a refusal that only a failing shop gives. A refused restock, such as one past the most stock allowed, isn't. */
    private fun Result<*, Refusal>.onFailure() {
        val refusal = getError() ?: return
        if (refusal.status == Shop.NO_ANSWER || refusal.status >= SERVER_ERROR) {
            failures.incrementAndGet()
        }
    }

    private companion object {
        const val EDIT = 0.5
        const val PRICE = 0.7
        const val LOW = 5
        const val RESTOCK = 50
        const val MAX_TRIES = 3
        const val ENGLISH = "en"
        const val NEW = " (new)"
        const val CONFLICT = 409
        const val SERVER_ERROR = 500
        val MIN_PRICE: BigDecimal = BigDecimal("0.50")
    }
}
