package io.dfox.commerce.shoppers

import io.dfox.commerce.api.AdminProduct
import io.dfox.commerce.api.Facet

/**
 * What a run reads from the shop once, before shoppers arrive, which every [Plan] is drawn against.
 *
 * @property products every product
 * @property facets the facets in each language shoppers ask in, by language tag
 */
data class Catalog(val products: List<AdminProduct>, val facets: Map<String, List<Facet>>)
