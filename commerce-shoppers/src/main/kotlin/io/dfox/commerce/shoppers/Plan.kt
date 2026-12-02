package io.dfox.commerce.shoppers

import kotlin.random.Random
import kotlin.uuid.Uuid

/**
 * Everything one shopper will do, drawn from a seed before the run, so that what they ask for
 * doesn't depend on how the shop answers or how fast.
 *
 * @property browse how they look through the products
 * @property nextPage whether they then read the page after
 * @property items what they add to a cart
 * @property changeQuantity the index in [items] of the item they add one more of, or null if they
 * don't
 * @property remove the index in [items] of the item they take out, or null if they don't
 * @property leaveCart whether they leave the cart rather than start a checkout
 * @property ending what they do once they've started a checkout
 */
data class Plan(
    val browse: Browse,
    val nextPage: Boolean,
    val items: List<PlannedItem>,
    val changeQuantity: Int?,
    val remove: Int?,
    val leaveCart: Boolean,
    val ending: Ending
) {
    /** The most of each product this plan could have in its cart at once */
    val demand: Map<Uuid, Int>
        get() = items.mapIndexed { index, item -> item.productId to item.quantity + if (index == changeQuantity) 1 else 0 }.toMap()

    /** How a shopper looks through the products, after reading the first page */
    sealed interface Browse {
        /** Reads only the first page */
        data object FirstPage : Browse

        /**
         * Searches for a word from a product's name.
         *
         * @property word the word
         */
        data class Search(val word: String) : Browse

        /**
         * Narrows the list to one value of one attribute.
         *
         * @property attribute the attribute and value, as `attributeId:value`
         */
        data class Narrow(val attribute: String) : Browse
    }

    /**
     * A product a shopper will add to their cart.
     *
     * @property productId the product
     * @property quantity how many
     */
    data class PlannedItem(val productId: Uuid, val quantity: Int)

    /** What a shopper does once they've started a checkout */
    sealed interface Ending {
        /** Cancels the checkout */
        data object Cancel : Ending

        /** Walks away, so the checkout expires with its stock */
        data object LeaveCheckout : Ending

        /**
         * Tries each payment in turn until one goes through, and gives up if none does.
         *
         * @property payments the payments to try
         * @property resend whether they send the one that worked again, as if its answer was lost
         */
        data class Pay(val payments: List<Payment>, val resend: Boolean) : Ending
    }

    /**
     * One try at paying.
     *
     * @property card the payment method's token
     * @property doubleClick whether they click "Pay" twice at once
     */
    data class Payment(val card: String, val doubleClick: Boolean)

    /** Draws plans */
    companion object {
        /**
         * Draws a plan. The shopper chooses from the products that were available when the run read the
         * catalog, which it stocks up before they arrive, so a product sold out on purpose stays sold out.
         *
         * @param random where every choice comes from
         * @param catalog the shop as the run read it
         * @param language the language the shopper asks in
         * @return the plan
         */
        fun draw(random: Random, catalog: Catalog, language: String): Plan {
            val browse = when {
                random.chance(SEARCH) -> catalog.products.randomOrNull(random)
                    ?.let { product -> product.translations[language]?.name ?: product.name }
                    ?.split(" ")?.firstOrNull()
                    ?.let { word -> Browse.Search(word) }
                random.chance(NARROW) -> catalog.facets[language].orEmpty().randomOrNull(random)?.let { facet ->
                    facet.values.randomOrNull(random)?.let { value -> Browse.Narrow("${facet.attributeId}:${value.value}") }
                }
                else -> null
            } ?: Browse.FirstPage
            val nextPage = random.chance(NEXT_PAGE)
            val items = catalog.products
                .filter { it.stock.available > 0 }
                .shuffled(random)
                .take(random.nextInt(1, 4))
                .map { product -> PlannedItem(product.id, quantity = random.nextInt(1, 3)) }
            val changeQuantity = items.indices.randomOrNull(random)?.takeIf { random.chance(CHANGE_QUANTITY) }
            val remove = items.indices.randomOrNull(random)?.takeIf { items.size > 1 && random.chance(REMOVE) }
            val leaveCart = random.chance(LEAVE_CART)
            val ending = when {
                random.chance(CANCEL) -> Ending.Cancel
                random.chance(LEAVE_CHECKOUT) -> Ending.LeaveCheckout
                else -> Ending.Pay(payments(random), resend = random.chance(RESEND))
            }
            return Plan(browse, nextPage, items, changeQuantity, remove, leaveCart, ending)
        }

        /**
         * Most pay with a card that works. The others pick a failing one, and after its decline
         * most try one that works, while the rest give up.
         */
        private fun payments(random: Random): List<Payment> {
            val first = Payment(
                card = if (random.chance(GOOD_CARD)) Shopper.GOOD else Shopper.FAILING.random(random),
                doubleClick = random.chance(DOUBLE_CLICK)
            )
            val again = Payment(Shopper.GOOD, doubleClick = random.chance(DOUBLE_CLICK))
            return if (first.card != Shopper.GOOD && random.chance(TRY_AGAIN)) listOf(first, again) else listOf(first)
        }

        /** Whether something that happens with [probability] happens this time */
        private fun Random.chance(probability: Double): Boolean = nextDouble() < probability

        // How likely each choice is. A quarter leave a full cart, much as real shops find.
        private const val SEARCH = 0.3
        private const val NARROW = 0.2
        private const val NEXT_PAGE = 0.2
        private const val CHANGE_QUANTITY = 0.1
        private const val REMOVE = 0.1
        private const val LEAVE_CART = 0.25
        private const val CANCEL = 0.05
        private const val LEAVE_CHECKOUT = 0.03
        private const val GOOD_CARD = 0.75
        private const val TRY_AGAIN = 0.7
        private const val DOUBLE_CLICK = 0.05
        private const val RESEND = 0.05
    }
}
