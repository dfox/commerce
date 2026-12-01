package io.dfox.commerce.api

import io.dfox.commerce.service.sales.cart.FacetView
import java.util.Locale
import kotlin.uuid.Uuid

/**
 * An attribute the product list can be narrowed by.
 *
 * @property attributeId the attribute
 * @property name its name, in the language the client asked for
 * @property values the values it has among the listings
 */
data class Facet(
    val attributeId: Uuid,
    val name: String,
    val values: List<FacetValue>
)

/**
 * One of a facet's values.
 *
 * @property value the value
 * @property count how many listings have it, a family being one, counting what's picked for the
 * other attributes but not for this one
 * @property picked whether the list is narrowed to it
 */
data class FacetValue(
    val value: String,
    val count: Int,
    val picked: Boolean
)

/**
 * Maps the facets for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return each facet, named in the first of [languages] its attribute has, in the order of their names
 */
fun List<FacetView>.toApi(languages: List<Locale.LanguageRange>): List<Facet> = map { it.toApi(languages) }.sortedBy { it.name }

/**
 * Maps a facet for clients.
 *
 * @param languages the languages the client asked for, in order of preference
 * @return its [Facet], named in the first of [languages] its attribute has
 */
fun FacetView.toApi(languages: List<Locale.LanguageRange>): Facet =
    Facet(
        attributeId = attribute.id.value,
        name = attribute.names.nameFor(languages),
        values = values.map { FacetValue(it.value.value, it.count, it.picked) }
    )
