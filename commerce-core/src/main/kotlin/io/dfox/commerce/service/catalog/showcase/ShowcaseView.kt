package io.dfox.commerce.service.catalog.showcase

import io.dfox.commerce.domain.catalog.showcase.Showcase
import io.dfox.commerce.service.sales.cart.ProductView

/**
 * A showcase with what's needed to show it.
 *
 * @property showcase the showcase
 * @property products each of its products as the shop shows it, in the showcase's order
 */
data class ShowcaseView(val showcase: Showcase, val products: List<ProductView>)
